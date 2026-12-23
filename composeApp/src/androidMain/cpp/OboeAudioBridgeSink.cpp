/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include <android/log.h>
#include <jni.h>
#include <oboe/Oboe.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>

namespace {

constexpr const char* kLogTag = "SpotubeOboeSink";
constexpr int32_t kChannels = 2;
constexpr uint64_t kRingCapacityFrames = 16384; // Power of 2 (~341 ms @ 48 kHz, ~85 ms @ 192 kHz)
constexpr uint64_t kRingMask = kRingCapacityFrames - 1;
constexpr int32_t kPreferredSampleRateHz = 48000;
constexpr int32_t kInitialBufferBursts = 2;
constexpr int32_t kMaxBufferBursts = 4;
constexpr int32_t kUnderflowRampFrames = 32; // ~0.67 ms @ 48 kHz linear ramp to zero
constexpr int32_t kTuneCheckWriteInterval = 16;
constexpr int32_t kJniChunkFrames = 512; // 1024 int16_t = 2 KB stack copy buffer
constexpr int64_t kStateChangeTimeoutNanos = 100 * oboe::kNanosPerMillisecond; // 100 ms

static_assert((kRingCapacityFrames & kRingMask) == 0, "Ring capacity must be a power of 2");

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, kLogTag, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)

/**
 * Lock-free single-producer, single-consumer stereo int16_t ring buffer.
 * Zero heap allocations after construction; safe for real-time audio callbacks.
 */
class StereoSpscRingBuffer {
public:
    StereoSpscRingBuffer() = default;

    // Producer thread only.
    int32_t writeFrames(const int16_t* src, int32_t frameCount) {
        if (frameCount <= 0) return 0;

        const uint64_t w = writeFrame_.load(std::memory_order_relaxed);
        const uint64_t r = readFrame_.load(std::memory_order_acquire);
        const uint64_t used = (w >= r) ? (w - r) : kRingCapacityFrames;
        const uint64_t freeFrames = (used < kRingCapacityFrames) ? (kRingCapacityFrames - used) : 0;
        const uint64_t toWrite = std::min(static_cast<uint64_t>(frameCount), freeFrames);
        if (toWrite == 0) return 0;

        const uint64_t startIdx = w & kRingMask;
        const uint64_t firstPart = std::min(toWrite, kRingCapacityFrames - startIdx);
        std::memcpy(
            buffer_ + (startIdx * kChannels),
            src,
            static_cast<size_t>(firstPart * kChannels) * sizeof(int16_t));

        const uint64_t secondPart = toWrite - firstPart;
        if (secondPart > 0) {
            std::memcpy(
                buffer_,
                src + (firstPart * kChannels),
                static_cast<size_t>(secondPart * kChannels) * sizeof(int16_t));
        }

        writeFrame_.store(w + toWrite, std::memory_order_release);
        return static_cast<int32_t>(toWrite);
    }

    // Consumer thread only (real-time audio callback).
    int32_t readFrames(int16_t* dst, int32_t frameCount) {
        if (frameCount <= 0) return 0;

        const uint64_t r = readFrame_.load(std::memory_order_relaxed);
        const uint64_t w = writeFrame_.load(std::memory_order_acquire);
        const uint64_t avail = (w >= r) ? (w - r) : 0;
        const uint64_t toRead = std::min(static_cast<uint64_t>(frameCount), avail);
        if (toRead == 0) return 0;

        const uint64_t startIdx = r & kRingMask;
        const uint64_t firstPart = std::min(toRead, kRingCapacityFrames - startIdx);
        std::memcpy(
            dst,
            buffer_ + (startIdx * kChannels),
            static_cast<size_t>(firstPart * kChannels) * sizeof(int16_t));

        const uint64_t secondPart = toRead - firstPart;
        if (secondPart > 0) {
            std::memcpy(
                dst + (firstPart * kChannels),
                buffer_,
                static_cast<size_t>(secondPart * kChannels) * sizeof(int16_t));
        }

        readFrame_.store(r + toRead, std::memory_order_release);
        return static_cast<int32_t>(toRead);
    }

    // Consumer thread (or producer while stream is paused/stopped).
    void drainToWriteCursor() {
        const uint64_t w = writeFrame_.load(std::memory_order_acquire);
        readFrame_.store(w, std::memory_order_release);
    }

    int32_t queuedFrames() const {
        const uint64_t w = writeFrame_.load(std::memory_order_acquire);
        const uint64_t r = readFrame_.load(std::memory_order_acquire);
        return (w >= r) ? static_cast<int32_t>(w - r) : 0;
    }

private:
    alignas(64) std::atomic<uint64_t> readFrame_{0};
    alignas(64) std::atomic<uint64_t> writeFrame_{0};
    int16_t buffer_[kRingCapacityFrames * kChannels]{};
};

/**
 * Shared callback-owned state passed to Oboe via `std::shared_ptr`.
 *
 * Holds NO reference to `oboe::AudioStream` or `OboeAudioBridgeSink` (zero reference cycles),
 * so Oboe's detached error thread can safely execute `onErrorAfterClose()` even if
 * `OboeAudioBridgeSink` is closed and deleted concurrently on another thread.
 */
class OboeCallbackState final
    : public oboe::AudioStreamDataCallback,
      public oboe::AudioStreamErrorCallback {
public:
    OboeCallbackState() = default;

    int32_t writeFrames(const int16_t* src, int32_t frameCount) {
        return ring_.writeFrames(src, frameCount);
    }

    int32_t queuedFrames() const {
        return ring_.queuedFrames();
    }

    void drainRing() {
        ring_.drainToWriteCursor();
        flushRequested_.store(false, std::memory_order_release);
    }

    void requestCallbackFlush() {
        flushRequested_.store(true, std::memory_order_release);
    }

    void clearPendingFlush() {
        flushRequested_.store(false, std::memory_order_release);
    }

    void resetDisconnected() {
        disconnected_.store(false, std::memory_order_release);
    }

    bool isDisconnected() const {
        return disconnected_.load(std::memory_order_acquire);
    }

    int64_t ringUnderrunCount() const {
        return ringUnderrunCount_.load(std::memory_order_relaxed);
    }

    int32_t lastCallbackFrames() const {
        return lastCallbackFrames_.load(std::memory_order_relaxed);
    }

    // Real-time audio callback (Oboe thread). Lock-free and allocation-free.
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* /*oboeStream*/,
        void* audioData,
        int32_t numFrames) override {
        auto* out = static_cast<int16_t*>(audioData);
        if (!out || numFrames <= 0) {
            return oboe::DataCallbackResult::Continue;
        }
        lastCallbackFrames_.store(numFrames, std::memory_order_relaxed);

        if (flushRequested_.exchange(false, std::memory_order_acq_rel)) {
            ring_.drainToWriteCursor();
            lastLeft_ = 0;
            lastRight_ = 0;
        }

        const int32_t framesRead = ring_.readFrames(out, numFrames);
        if (framesRead == numFrames) {
            lastLeft_ = out[(numFrames - 1) * kChannels];
            lastRight_ = out[(numFrames - 1) * kChannels + 1];
            return oboe::DataCallbackResult::Continue;
        }

        // Partial or complete ring underrun: ramp down smoothly to zero to avoid pops.
        ringUnderrunCount_.fetch_add(1, std::memory_order_relaxed);
        if (framesRead > 0) {
            lastLeft_ = out[(framesRead - 1) * kChannels];
            lastRight_ = out[(framesRead - 1) * kChannels + 1];
        }

        const int32_t missingFrames = numFrames - framesRead;
        if (lastLeft_ != 0 || lastRight_ != 0) {
            const int32_t rampFrames = std::min(missingFrames, kUnderflowRampFrames);
            for (int32_t i = 0; i < rampFrames; ++i) {
                const float scale =
                    static_cast<float>(rampFrames - 1 - i) / static_cast<float>(rampFrames);
                const int32_t idx = (framesRead + i) * kChannels;
                out[idx] = static_cast<int16_t>(static_cast<float>(lastLeft_) * scale);
                out[idx + 1] = static_cast<int16_t>(static_cast<float>(lastRight_) * scale);
            }
            const int32_t lastIdx = (framesRead + rampFrames - 1) * kChannels;
            lastLeft_ = out[lastIdx];
            lastRight_ = out[lastIdx + 1];

            const int32_t zeroFrames = missingFrames - rampFrames;
            if (zeroFrames > 0) {
                std::memset(
                    out + ((framesRead + rampFrames) * kChannels),
                    0,
                    static_cast<size_t>(zeroFrames * kChannels) * sizeof(int16_t));
            }
        } else {
            std::memset(
                out + (framesRead * kChannels),
                0,
                static_cast<size_t>(missingFrames * kChannels) * sizeof(int16_t));
        }

        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream* /*oboeStream*/, oboe::Result error) override {
        LOGW("Oboe stream error after close (%s); marking disconnected for reopen",
             oboe::convertToText(error));
        disconnected_.store(true, std::memory_order_release);
    }

private:
    StereoSpscRingBuffer ring_;
    // Audio callback thread-only state.
    int16_t lastLeft_{0};
    int16_t lastRight_{0};

    std::atomic<bool> disconnected_{false};
    std::atomic<bool> flushRequested_{false};
    std::atomic<int64_t> ringUnderrunCount_{0};
    std::atomic<int32_t> lastCallbackFrames_{0};
};

class OboeAudioBridgeSink final {
public:
    OboeAudioBridgeSink() : callbackState_(std::make_shared<OboeCallbackState>()) {}

    ~OboeAudioBridgeSink() {
        close();
    }

    bool open() {
        std::lock_guard<std::mutex> lock(streamMutex_);

        struct CandidateConfig {
            const char* label;
            oboe::AudioApi api;
            oboe::Usage usage;
            oboe::ContentType contentType;
            oboe::SharingMode sharing;
            int32_t sampleRate;
            bool isLowLatency{false};
            int32_t actualSampleRate{kPreferredSampleRateHz};
            int32_t framesPerBurst{0};
            double burstMs{0.0};
        };

        auto isStrictlyBetter = [](const CandidateConfig& a, const CandidateConfig& b) -> bool {
            if (a.isLowLatency != b.isLowLatency) return a.isLowLatency;
            const bool a48 = (a.actualSampleRate == kPreferredSampleRateHz);
            const bool b48 = (b.actualSampleRate == kPreferredSampleRateHz);
            if (a48 != b48) return a48;
            return a.burstMs < b.burstMs;
        };

        auto isGreatFastPath = [](const std::shared_ptr<oboe::AudioStream>& s) -> bool {
            if (!s) return false;
            const bool low = s->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
            const int32_t rate = s->getSampleRate();
            const int32_t burst = s->getFramesPerBurst();
            const double burstMs = (rate > 0) ? (burst * 1000.0 / rate) : 0.0;
            return low && rate == kPreferredSampleRateHz && burst > 0 && burstMs <= 10.5;
        };

        auto logOpened = [](const char* label, const std::shared_ptr<oboe::AudioStream>& s) {
            LOGI("Oboe probe [%s]: api=%s sharing=%s perf=%s rate=%dHz burst=%d buf=%d/%d",
                 label,
                 s->getAudioApi() == oboe::AudioApi::AAudio ? "AAudio" : "OpenSLES",
                 s->getSharingMode() == oboe::SharingMode::Exclusive ? "Exclusive" : "Shared",
                 s->getPerformanceMode() == oboe::PerformanceMode::LowLatency ? "LowLatency" : "Other",
                 s->getSampleRate(),
                 s->getFramesPerBurst(),
                 s->getBufferSizeInFrames(),
                 s->getBufferCapacityInFrames());
        };

        std::shared_ptr<oboe::AudioStream> chosenStream;
        CandidateConfig chosenConfig{};
        bool hasBest = false;
        CandidateConfig bestConfig{};

        // Candidate 1: default API, Usage::Media, ContentType::Music, prefer 48 kHz
        CandidateConfig c1{"Media", oboe::AudioApi::Unspecified, oboe::Usage::Media,
                           oboe::ContentType::Music, oboe::SharingMode::Exclusive, kPreferredSampleRateHz};
        std::shared_ptr<oboe::AudioStream> s1;
        if (openCandidate(c1.api, c1.usage, c1.contentType, c1.sharing, c1.sampleRate, s1)) {
            logOpened(c1.label, s1);
            c1.isLowLatency = s1->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
            c1.actualSampleRate = s1->getSampleRate();
            c1.framesPerBurst = s1->getFramesPerBurst() > 0 ? s1->getFramesPerBurst() : 192;
            c1.burstMs = (c1.actualSampleRate > 0) ? (c1.framesPerBurst * 1000.0 / c1.actualSampleRate) : 4.0;
            if (isGreatFastPath(s1)) {
                chosenStream = std::move(s1);
                chosenConfig = c1;
            } else {
                bestConfig = c1;
                bestConfig.sharing = s1->getSharingMode();
                hasBest = true;
                s1->close();
                s1.reset();
            }
        }

        // Candidate 2: AAudio, Usage::Game, ContentType::Music, prefer 48 kHz
        if (!chosenStream) {
            CandidateConfig c2{"AAudio-Game", oboe::AudioApi::AAudio, oboe::Usage::Game,
                               oboe::ContentType::Music, oboe::SharingMode::Exclusive, kPreferredSampleRateHz};
            std::shared_ptr<oboe::AudioStream> s2;
            if (openCandidate(c2.api, c2.usage, c2.contentType, c2.sharing, c2.sampleRate, s2)) {
                logOpened(c2.label, s2);
                c2.isLowLatency = s2->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
                c2.actualSampleRate = s2->getSampleRate();
                c2.framesPerBurst = s2->getFramesPerBurst() > 0 ? s2->getFramesPerBurst() : 192;
                c2.burstMs = (c2.actualSampleRate > 0) ? (c2.framesPerBurst * 1000.0 / c2.actualSampleRate) : 4.0;
                c2.sharing = s2->getSharingMode();
                if (isGreatFastPath(s2)) {
                    chosenStream = std::move(s2);
                    chosenConfig = c2;
                } else {
                    if (!hasBest || isStrictlyBetter(c2, bestConfig)) {
                        bestConfig = c2;
                        hasBest = true;
                    }
                    s2->close();
                    s2.reset();
                }
            }
        }

        // Candidate 3: OpenSLES, Usage::Game, ContentType::Music, Shared, 48000 Hz
        if (!chosenStream) {
            CandidateConfig c3{"OpenSLES-Game", oboe::AudioApi::OpenSLES, oboe::Usage::Game,
                               oboe::ContentType::Music, oboe::SharingMode::Shared, kPreferredSampleRateHz};
            std::shared_ptr<oboe::AudioStream> s3;
            if (openCandidate(c3.api, c3.usage, c3.contentType, c3.sharing, c3.sampleRate, s3)) {
                logOpened(c3.label, s3);
                c3.isLowLatency = s3->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
                c3.actualSampleRate = s3->getSampleRate();
                c3.framesPerBurst = s3->getFramesPerBurst() > 0 ? s3->getFramesPerBurst() : 192;
                c3.burstMs = (c3.actualSampleRate > 0) ? (c3.framesPerBurst * 1000.0 / c3.actualSampleRate) : 4.0;
                c3.sharing = s3->getSharingMode();
                if (!hasBest || isStrictlyBetter(c3, bestConfig)) {
                    chosenStream = std::move(s3);
                    chosenConfig = c3;
                } else {
                    s3->close();
                    s3.reset();
                }
            }
        }

        // Reopen best earlier candidate if Candidate 3 did not beat it.
        if (!chosenStream && hasBest) {
            std::shared_ptr<oboe::AudioStream> sBest;
            if (openCandidate(bestConfig.api, bestConfig.usage, bestConfig.contentType,
                              bestConfig.sharing, bestConfig.sampleRate, sBest)) {
                logOpened("BestReopen", sBest);
                chosenStream = std::move(sBest);
                chosenConfig = bestConfig;
            }
        }

        if (!chosenStream) {
            LOGE("Oboe failed to open any audio stream candidate");
            stream_.reset();
            return false;
        }

        stream_ = std::move(chosenStream);
        sampleRate_ = stream_->getSampleRate();
        framesPerBurst_ = stream_->getFramesPerBurst();
        if (framesPerBurst_ <= 0) {
            framesPerBurst_ = 192;
        }
        bufferCapacityInFrames_ = stream_->getBufferCapacityInFrames();
        isGameUsage_ = (chosenConfig.usage == oboe::Usage::Game);

        int32_t initialBursts = kInitialBufferBursts;
        const double burstMs = (sampleRate_ > 0) ? (framesPerBurst_ * 1000.0 / sampleRate_) : 4.0;
        if (burstMs >= 25.0) {
            initialBursts = 1;
            maxBufferBursts_ = 2;
        } else if (burstMs >= 12.0) {
            initialBursts = 2;
            maxBufferBursts_ = 3;
        } else {
            initialBursts = kInitialBufferBursts;
            maxBufferBursts_ = kMaxBufferBursts;
        }

        const int32_t initialTarget = computeClampedBufferFrames(initialBursts);
        const auto tuneResult = stream_->setBufferSizeInFrames(initialTarget);
        if (!tuneResult) {
            LOGW("Initial setBufferSizeInFrames(%d) failed: %s",
                 initialTarget,
                 oboe::convertToText(tuneResult.error()));
        }

        const auto xrunInit = stream_->getXRunCount();
        lastObservedXRunCount_ = xrunInit ? xrunInit.value() : 0;
        currentBufferBursts_ = initialBursts;
        callbackState_->drainRing();
        callbackState_->resetDisconnected();

        LOGI("Oboe stream opened (%s): api=%s sharing=%s perf=%s usage=%s rate=%dHz burst=%d buf=%d/%d maxBursts=%d",
             chosenConfig.label,
             stream_->getAudioApi() == oboe::AudioApi::AAudio ? "AAudio" : "OpenSLES",
             stream_->getSharingMode() == oboe::SharingMode::Exclusive ? "Exclusive" : "Shared",
             stream_->getPerformanceMode() == oboe::PerformanceMode::LowLatency ? "LowLatency" : "Other",
             isGameUsage_ ? "Game" : "Media",
             sampleRate_,
             framesPerBurst_,
             stream_->getBufferSizeInFrames(),
             bufferCapacityInFrames_,
             maxBufferBursts_);
        return true;
    }

    bool start() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return false;
        callbackState_->clearPendingFlush();
        const oboe::Result result = stream_->requestStart();
        if (result != oboe::Result::OK) {
            LOGE("Oboe requestStart failed: %s", oboe::convertToText(result));
            return false;
        }
        return true;
    }

    void pause() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return;
        const oboe::Result result = stream_->pause(kStateChangeTimeoutNanos);
        if (result != oboe::Result::OK && result != oboe::Result::ErrorInvalidState) {
            LOGW("Oboe pause returned: %s", oboe::convertToText(result));
        }
    }

    void resume() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return;
        // Clear any leftover flush flag so the freshly primed burst is never discarded on first callback.
        callbackState_->clearPendingFlush();
        const oboe::Result result = stream_->requestStart();
        if (result != oboe::Result::OK) {
            LOGW("Oboe resume (requestStart) returned: %s", oboe::convertToText(result));
        }
    }

    void flush() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) {
            callbackState_->drainRing();
            return;
        }
        oboe::StreamState state = stream_->getState();
        if (state == oboe::StreamState::Pausing) {
            oboe::StreamState nextState = oboe::StreamState::Uninitialized;
            stream_->waitForStateChange(state, &nextState, kStateChangeTimeoutNanos);
            state = nextState;
        }
        if (state == oboe::StreamState::Paused) {
            const oboe::Result result = stream_->flush(kStateChangeTimeoutNanos);
            if (result != oboe::Result::OK && result != oboe::Result::ErrorUnimplemented) {
                LOGW("Oboe flush returned: %s", oboe::convertToText(result));
            }
            callbackState_->drainRing();
        } else if (state == oboe::StreamState::Open ||
                   state == oboe::StreamState::Stopped ||
                   state == oboe::StreamState::Flushed ||
                   state == oboe::StreamState::Disconnected) {
            callbackState_->drainRing();
        } else {
            // Stream is actively pulling callbacks; let onAudioReady drain safely.
            callbackState_->requestCallbackFlush();
        }
    }

    void close() {
        std::shared_ptr<oboe::AudioStream> streamToClose;
        {
            std::lock_guard<std::mutex> lock(streamMutex_);
            streamToClose = std::move(stream_);
        }
        if (streamToClose) {
            // Oboe close() stops the audio thread; callbackState_ stays alive via shared_ptr
            // if Oboe's detached error thread is still invoking onErrorAfterClose().
            streamToClose->close();
        }
    }

    int32_t writeSamplesFromJni(JNIEnv* env, jshortArray samples, jint offset, jint count) {
        if (!samples || offset < 0 || count <= 0) return 0;

        const jsize arrayLen = env->GetArrayLength(samples);
        if (offset >= arrayLen) return 0;
        const int32_t clampedCount = std::min(static_cast<int32_t>(count),
                                              static_cast<int32_t>(arrayLen - offset));
        const int32_t totalFrames = clampedCount / kChannels;
        if (totalFrames <= 0) return 0;

        int16_t chunk[kJniChunkFrames * kChannels];
        int32_t framesWrittenTotal = 0;

        while (framesWrittenTotal < totalFrames) {
            const int32_t batchFrames = std::min(kJniChunkFrames, totalFrames - framesWrittenTotal);
            const jsize srcOffset = offset + (framesWrittenTotal * kChannels);
            const jsize batchSamples = batchFrames * kChannels;

            env->GetShortArrayRegion(samples, srcOffset, batchSamples, chunk);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }

            const int32_t pushed = callbackState_->writeFrames(chunk, batchFrames);
            framesWrittenTotal += pushed;
            if (pushed < batchFrames) {
                // Ring is full; return what was written without blocking in JNI.
                break;
            }
        }

        if ((++writeCounter_ % kTuneCheckWriteInterval) == 0) {
            maybeTuneBufferOffCallback();
        }

        return framesWrittenTotal * kChannels;
    }

    int32_t getQueuedFrames() const {
        return callbackState_->queuedFrames();
    }

    int32_t getSampleRate() const {
        return sampleRate_;
    }

    int32_t getFramesPerBurst() const {
        return framesPerBurst_;
    }

    int32_t getBufferSizeInFrames() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        return stream_ ? stream_->getBufferSizeInFrames() : 0;
    }

    int32_t getBufferCapacityInFrames() const {
        return bufferCapacityInFrames_;
    }

    double getLatencyMillis() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return -1.0;
        const auto result = stream_->calculateLatencyMillis();
        if (!result || result.value() < 0.0) {
            return -1.0;
        }
        return result.value();
    }

    int32_t getXRunCount() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return 0;
        const auto result = stream_->getXRunCount();
        return result ? result.value() : 0;
    }

    int64_t getRingUnderrunCount() const {
        return callbackState_->ringUnderrunCount();
    }

    int32_t getLastCallbackFrames() const {
        return callbackState_->lastCallbackFrames();
    }

    bool isGameUsage() const {
        return isGameUsage_;
    }

    bool isExclusive() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        return stream_ && stream_->getSharingMode() == oboe::SharingMode::Exclusive;
    }

    bool isAAudio() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        return stream_ && stream_->getAudioApi() == oboe::AudioApi::AAudio;
    }

    bool isLowLatency() {
        std::lock_guard<std::mutex> lock(streamMutex_);
        return stream_ && stream_->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
    }

    bool isDisconnected() {
        if (callbackState_->isDisconnected()) {
            return true;
        }
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return true;
        const oboe::StreamState state = stream_->getState();
        return state == oboe::StreamState::Disconnected || state == oboe::StreamState::Closed;
    }

private:
    bool openCandidate(
        oboe::AudioApi api,
        oboe::Usage usage,
        oboe::ContentType contentType,
        oboe::SharingMode sharing,
        int32_t sampleRate,
        std::shared_ptr<oboe::AudioStream>& out) {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setAudioApi(api)
            ->setFormat(oboe::AudioFormat::I16)
            ->setFormatConversionAllowed(true)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setUsage(usage)
            ->setContentType(contentType)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setSharingMode(sharing)
            ->setSampleRate(sampleRate)
            ->setDataCallback(
                std::static_pointer_cast<oboe::AudioStreamDataCallback>(callbackState_))
            ->setErrorCallback(
                std::static_pointer_cast<oboe::AudioStreamErrorCallback>(callbackState_));

        oboe::Result result = builder.openStream(out);
        if (result != oboe::Result::OK && sharing == oboe::SharingMode::Exclusive) {
            LOGW("Oboe Exclusive open failed (%s); retrying with SharingMode::Shared",
                 oboe::convertToText(result));
            builder.setSharingMode(oboe::SharingMode::Shared);
            result = builder.openStream(out);
        }
        if (result != oboe::Result::OK && sampleRate != oboe::kUnspecified) {
            LOGW("Oboe rate=%dHz open failed (%s); retrying with kUnspecified + Shared",
                 sampleRate,
                 oboe::convertToText(result));
            builder.setSharingMode(oboe::SharingMode::Shared);
            builder.setSampleRate(oboe::kUnspecified);
            result = builder.openStream(out);
        }
        if (result != oboe::Result::OK) {
            LOGW("Oboe candidate open failed (%s)", oboe::convertToText(result));
            out.reset();
            return false;
        }
        return true;
    }

    int32_t computeClampedBufferFrames(int32_t bursts) const {
        const int32_t desired = bursts * framesPerBurst_;
        if (bufferCapacityInFrames_ > 0) {
            return std::min(desired, bufferCapacityInFrames_);
        }
        return desired;
    }

    // Off-callback bounded latency tuner: +1 burst per xrun increase, capped at maxBufferBursts_.
    void maybeTuneBufferOffCallback() {
        if (currentBufferBursts_ >= maxBufferBursts_) return;

        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return;

        const auto xrunResult = stream_->getXRunCount();
        if (!xrunResult) return;

        const int32_t xruns = xrunResult.value();
        if (xruns > lastObservedXRunCount_) {
            lastObservedXRunCount_ = xruns;
            if (currentBufferBursts_ < maxBufferBursts_) {
                ++currentBufferBursts_;
                const int32_t newTarget = computeClampedBufferFrames(currentBufferBursts_);
                const auto res = stream_->setBufferSizeInFrames(newTarget);
                if (res) {
                    LOGI("Oboe latency tuner bumped buffer on xrun=%d -> %d bursts (%d frames)",
                         xruns,
                         currentBufferBursts_,
                         res.value());
                }
            }
        }
    }

    std::shared_ptr<OboeCallbackState> callbackState_;
    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;

    int32_t sampleRate_{0};
    int32_t framesPerBurst_{192};
    int32_t bufferCapacityInFrames_{0};
    int32_t currentBufferBursts_{kInitialBufferBursts};
    int32_t maxBufferBursts_{kMaxBufferBursts};
    int32_t lastObservedXRunCount_{0};
    uint32_t writeCounter_{0};
    bool isGameUsage_{false};
};

inline OboeAudioBridgeSink* fromHandle(jlong handle) {
    return (handle == 0) ? nullptr : reinterpret_cast<OboeAudioBridgeSink*>(handle);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeOpen(
    JNIEnv* /*env*/,
    jclass /*clazz*/) {
    auto sink = std::make_unique<OboeAudioBridgeSink>();
    if (!sink->open()) {
        return 0;
    }
    return reinterpret_cast<jlong>(sink.release());
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeStart(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    if (!sink) return JNI_FALSE;
    return sink->start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeWrite(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jshortArray samples,
    jint offset,
    jint count) {
    auto* sink = fromHandle(handle);
    if (!sink) return 0;
    return sink->writeSamplesFromJni(env, samples, offset, count);
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetQueuedFrames(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getQueuedFrames() : 0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetSampleRate(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getSampleRate() : 0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetFramesPerBurst(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getFramesPerBurst() : 0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetBufferSizeInFrames(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getBufferSizeInFrames() : 0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetBufferCapacityInFrames(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getBufferCapacityInFrames() : 0;
}

JNIEXPORT jdouble JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetLatencyMillis(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getLatencyMillis() : -1.0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetXRunCount(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getXRunCount() : 0;
}

JNIEXPORT jlong JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetRingUnderrunCount(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getRingUnderrunCount() : 0;
}

JNIEXPORT jint JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeGetLastCallbackFrames(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return sink ? sink->getLastCallbackFrames() : 0;
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeIsGameUsage(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return (sink && sink->isGameUsage()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeIsExclusive(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return (sink && sink->isExclusive()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeIsAAudio(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return (sink && sink->isAAudio()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeIsLowLatency(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return (sink && sink->isLowLatency()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeIsDisconnected(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    return (!sink || sink->isDisconnected()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativePause(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    if (sink) sink->pause();
}

JNIEXPORT void JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeResume(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    if (sink) sink->resume();
}

JNIEXPORT void JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeFlush(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    if (sink) sink->flush();
}

JNIEXPORT void JNICALL
Java_org_spotube_spotube_core_audiobridge_OboeNativeBridge_nativeClose(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle) {
    auto* sink = fromHandle(handle);
    if (!sink) return;
    sink->close();
    delete sink;
}

} // extern "C"

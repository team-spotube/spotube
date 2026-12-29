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

package org.spotube.spotube.modules.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.spotube.millennium.theme.MillenniumPalette
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioFormat
import org.spotube.plugin_interfaces.plugin_apis.audio.AudioQuality
import org.spotube.spotube.core.audioplayer.analysis.LoudnessNormalization
import org.spotube.spotube.core.audioplayer.equalizer.EqualizerSettings
import org.spotube.spotube.core.paths.Paths

@Serializable
enum class Theme {
    LIGHT,
    DARK,
    SYSTEM,
}

@Serializable
enum class DownloadFolderLocation {
    PUBLIC,
    APP_DATA,
    APP_CACHE,
}

@Serializable
data class UserSettings(
    // Language and Region
    // Stored under a new name: the old "language" field was persisted as EN for everyone while
    // it had no effect, so reading it would force English on existing users.
    @SerialName("appLanguage")
    val language: SupportedLanguages = SupportedLanguages.SYSTEM,
    // Null until the user picks one: the device's region then applies (see [effectiveCountry]). Stored
    // under a new name because the old "country" field was persisted as BD for everyone, chosen or not.
    @SerialName("countryChoice")
    val country: CountryCode? = null,

    // Appearance
    val theme: Theme = Theme.SYSTEM,
    val palette: MillenniumPalette = MillenniumPalette.Blue,
    /**
     * Selected theme: `builtin:millennium` (the plain Millennium look, whose accent is [palette]), `builtin:modern`, or the
     * id of an installed theme package. Null and the older `builtin:blue/orange/lime` values mean Millennium.
     */
    val selectedThemeId: String? = null,
    /** The user's values for each theme's parameters, keyed `"<themeId>.<parameter>"`; absent means the theme's default. */
    val themeParameters: Map<String, String> = emptyMap(),
    /** Keeps decorative motion still (`LocalReducedMotion`). */
    val reducedMotion: Boolean = false,
    /** Plays a track's canvas video in Now Playing, instead of its cover, when the lyrics source has one. */
    val nowPlayingCanvas: Boolean = true,
    // Playback
    val streamingMusicFormat: AudioFormat = defaultStreamingMusicFormat(),
    val streamingMusicQuality: AudioQuality = AudioQuality.Lossy(bitrate = 256_000),
    val enableMusicCaching: Boolean = true,
    val cacheFolder: String? = null,
    val cacheSizeLimitMB: Long = -1L,
    val enableEndlessPlayback: Boolean = true,
    val playbackProxyServerPort: Int = 14769,
    /** Saved player volume (0..1), restored and persisted by `VolumePersistenceService`. */
    val playerVolume: Float = 1f,
    /** Applied to this device's own output by `EqualizerService`. */
    val equalizer: EqualizerSettings = EqualizerSettings(),
    /** Seconds the end of a track overlaps the next (`CrossfadeService`); 0 is off. */
    val crossfadeSeconds: Int = 0,
    /** The output picked in the app (`AudioOutput.id`); null follows the system. `AudioOutputService`. */
    val audioOutputId: String? = null,
    /** Plays every track at about the same loudness (`NormalizationService`). */
    val loudnessNormalization: LoudnessNormalization = LoudnessNormalization.OFF,
    /**
     * Crossfades start where the music ends (trailing silence skipped) and follow a track's own
     * fade-out, and tracks of one album play back to back (`CrossfadeService`).
     */
    val smartTransitions: Boolean = true,
    /** Remembers what was played, on this device only (`ListeningHistoryRecorder`). */
    val listeningHistoryEnabled: Boolean = true,
    // Remote Control (LAN)
    val allowRemoteControl: Boolean = false,
    val allowedRemoteDevices: List<String> = emptyList(),
    val remoteControlDeviceName: String = "",
    val remoteControlDeviceId: String = "",
    // Group Jam
    val jamParticipantName: String = "",
    /** Room server (https://github.com/team-spotube/jam-server); self-hosters point this at their own deployment. */
    val jamServerUrl: String = DEFAULT_JAM_SERVER_URL,
    val lastJamCode: String = "",
    /** Random per-install secret behind this device's jam identities (see `jamParticipantKey`). */
    val jamDeviceKey: String = "",
    // Downloads
    val overloadedDownloadFolder: String? = null, // When null, uses downloadFolderLocation
    val downloadFolderLocation: DownloadFolderLocation = DownloadFolderLocation.PUBLIC,
    val localMediaFolders: List<String> = emptyList(),
    val localMediaFolderBookmarks: Map<String, String> = emptyMap(),
    val downloadMusicFormat: AudioFormat =
        AudioFormat(
            codec = "aac",
            container = "mp4",
            qualities =
                listOf(
                    AudioQuality.Lossy(bitrate = 44_000),
                    AudioQuality.Lossy(bitrate = 96_000),
                    AudioQuality.Lossy(bitrate = 128_000),
                    AudioQuality.Lossy(bitrate = 256_000),
                ),
        ),
    val downloadMusicQuality: AudioQuality = AudioQuality.Lossy(bitrate = 256_000),
    // Desktop
    val minimizeToTray: Boolean = false,
    val discordRichPresence: Boolean = true,
    // Updates
    val autoCheckForUpdates: Boolean = true,
    val ignoredAppUpdateVersion: String? = null,
    val ignoredPluginUpdateVersions: Map<String, String> = emptyMap(),
    /** Theme id -> the update version the user chose to ignore. */
    val ignoredThemeUpdateVersions: Map<String, String> = emptyMap(),
    // Support
    val supportRemindersEnabled: Boolean = true,
    val lastSupportReminderEpochMs: Long = 0L,
    // Lyrics
    val lyrics: LyricsSettings = LyricsSettings(),
)

/**
 * Lyrics view preferences.
 *
 * @property sizePercent text size of the lyrics view, [LYRICS_SIZE_RANGE].
 * @property blurInactiveLines blur lines by their distance from the active one.
 * @property showRomanization show a romanization under lines that carry one.
 * @property offsetMs shifts the lyrics against playback, [LYRICS_OFFSET_RANGE]; positive shows them later.
 * @property dynamicBackground blurred, slowly turning cover art behind the lyrics view.
 * @property glow halo around the syllable being sung.
 * @property letterEmphasis animate long held syllables letter by letter.
 * @property springAnimations smooth scale and lift with springs (slight overshoot); off follows
 * the curves exactly.
 * @property showBackgroundVocals show background vocals under the lead line.
 * @property interludeDots show the three dots during instrumental gaps.
 * @property centerAligned center the lines instead of starting them at the left (duets keep sides).
 * @property canvasMode where to show the track's canvas video when the lyrics source has one.
 */
@Serializable
data class LyricsSettings(
    val sizePercent: Int = 100,
    val blurInactiveLines: Boolean = true,
    val showRomanization: Boolean = true,
    val offsetMs: Int = 0,
    val dynamicBackground: Boolean = true,
    val glow: Boolean = true,
    val letterEmphasis: Boolean = true,
    val springAnimations: Boolean = true,
    val showBackgroundVocals: Boolean = true,
    val interludeDots: Boolean = true,
    val centerAligned: Boolean = false,
    val canvasMode: LyricsCanvasMode = LyricsCanvasMode.OFF,
    /** Android: the line being sung takes the artist's place in the lock screen and notification player. */
    val lockScreenLyrics: Boolean = true,
)

/** Where the lyrics view shows a track's canvas video. */
@Serializable
enum class LyricsCanvasMode {
    /** Never; the cover art is used as before. */
    OFF,

    /** Full-bleed behind the lyrics, in place of the blurred cover. */
    BACKGROUND,

    /** In place of the cover art. */
    COVER,
}

val LYRICS_SIZE_RANGE = 60..200
val LYRICS_OFFSET_RANGE = -3_000..3_000

/** Resolves the selected download location, while preserving older custom-folder settings. */
fun UserSettings.downloadFolderPath(paths: Paths): String =
    overloadedDownloadFolder?.takeIf(String::isNotBlank) ?: when (downloadFolderLocation) {
        DownloadFolderLocation.PUBLIC -> paths.getUserDownloadsDirPath()
        DownloadFolderLocation.APP_DATA -> "${paths.getApplicationDataDirPath()}/downloads"
        DownloadFolderLocation.APP_CACHE -> "${paths.getApplicationCacheDirPath()}/downloads"
    }

/** The public Group Jam room server. */
const val DEFAULT_JAM_SERVER_URL = "https://jam.spotube.cc"

/** Whether [url] can be a room server address (http(s), or ws(s) for self-hosters). */
internal fun isJamServerUrl(url: String): Boolean = Regex("^(https?|wss?)://[^\\s/?#]+(/\\S*)?$", RegexOption.IGNORE_CASE).matches(url.trim())

/** opus/webm on every platform: all of their players (ExoPlayer, VLC) can play it. */
internal fun defaultStreamingMusicFormat(): AudioFormat =
    AudioFormat(
        codec = "opus",
        container = "webm",
        qualities =
            listOf(
                AudioQuality.Lossy(bitrate = 44_000),
                AudioQuality.Lossy(bitrate = 96_000),
                AudioQuality.Lossy(bitrate = 128_000),
                AudioQuality.Lossy(bitrate = 256_000),
            ),
    )

/** The region in use: the user's choice, else the device's region. */
val UserSettings.effectiveCountry: CountryCode
    get() = country ?: CountryCode.device

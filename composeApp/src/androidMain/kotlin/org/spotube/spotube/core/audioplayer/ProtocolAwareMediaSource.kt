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

package org.spotube.spotube.core.audioplayer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol

/**
 * ExoPlayer picks the DASH, HLS or progressive source from the media item alone and, unlike the other
 * players, never looks at the response. Spotube only knows which one a track needs once its stream is
 * resolved, so tracks from the playback proxy get a source that asks the proxy first.
 */
@OptIn(UnstableApi::class)
internal class ProtocolAwareMediaSourceFactory(
    private val delegate: DefaultMediaSourceFactory
) : MediaSource.Factory by delegate {
    constructor(context: Context) : this(DefaultMediaSourceFactory(context))

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val proxied = mediaItem.localConfiguration?.uri?.let(::proxiedTrack)
            ?: return delegate.createMediaSource(mediaItem)
        return ProtocolAwareMediaSource(mediaItem, proxied, delegate)
    }
}

/** The proxy's base URL and the (still encoded) id of the track that [uri] plays. */
internal class ProxiedTrack(val baseUrl: String, val encodedId: String)

private fun proxiedTrack(uri: Uri): ProxiedTrack? {
    val segments = uri.encodedPath?.trim('/')?.split('/') ?: return null
    if (uri.scheme != "http" || uri.host != "127.0.0.1" || segments.size != 2) return null
    if (segments[0] != "stream" && segments[0] != "manifest") return null
    return ProxiedTrack("http://${uri.encodedAuthority}", segments[1])
}

@OptIn(UnstableApi::class)
private class ProtocolAwareMediaSource(
    private var item: MediaItem,
    private val track: ProxiedTrack,
    private val factory: MediaSource.Factory
) : CompositeMediaSource<Unit>() {
    private var child: MediaSource? = null

    /** Distinguishes this preparation from one that was released while its lookup was running. */
    private var preparation: Any? = null

    override fun getMediaItem(): MediaItem = item

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean =
        mediaItem.localConfiguration?.uri == item.localConfiguration?.uri &&
            child?.canUpdateMediaItem(mediaItem.childItem(child?.mediaItem)) != false

    override fun updateMediaItem(mediaItem: MediaItem) {
        item = mediaItem
        child?.let { it.updateMediaItem(mediaItem.childItem(it.mediaItem)) }
    }

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val current = Any()
        preparation = current
        val handler: Handler = Util.createHandlerForCurrentLooper()
        lookups.execute {
            val protocol = lookUpProtocol()
            handler.post {
                if (preparation !== current) return@post
                val source = factory.createMediaSource(item.forProtocol(protocol))
                child = source
                prepareChildSource(Unit, source)
            }
        }
    }

    override fun releaseSourceInternal() {
        preparation = null
        super.releaseSourceInternal()
        child = null
    }

    override fun onChildSourceInfoRefreshed(childSourceId: Unit, mediaSource: MediaSource, newTimeline: Timeline) =
        refreshSourceInfo(newTimeline)

    // Only called once the child has published its timeline.
    override fun createPeriod(
        id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long
    ): MediaPeriod = checkNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        child?.releasePeriod(mediaPeriod)
    }

    /** A failed lookup plays as a plain stream, whose own request then reports the actual error. */
    private fun lookUpProtocol(): StreamProtocol = try {
        val connection = URL("${track.baseUrl}/protocol/${track.encodedId}").openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = RESOLVE_TIMEOUT_MS
        try {
            StreamProtocol.valueOf(connection.inputStream.bufferedReader().use { it.readText() }.trim())
        } finally {
            connection.disconnect()
        }
    } catch (e: Exception) {
        Log.w("AudioPlayer", "Could not look up the stream protocol", e)
        StreamProtocol.PROGRESSIVE
    }

    private fun MediaItem.forProtocol(protocol: StreamProtocol): MediaItem {
        val (path, mimeType) = when (protocol) {
            StreamProtocol.DASH -> "manifest" to MimeTypes.APPLICATION_MPD
            StreamProtocol.HLS -> "manifest" to MimeTypes.APPLICATION_M3U8
            StreamProtocol.PROGRESSIVE -> "stream" to null
        }
        return buildUpon().setUri("${track.baseUrl}/$path/${track.encodedId}").setMimeType(mimeType).build()
    }

    /** This item with the address and type the child was created with. */
    private fun MediaItem.childItem(current: MediaItem?): MediaItem {
        val configuration = current?.localConfiguration ?: return this
        return buildUpon().setUri(configuration.uri).setMimeType(configuration.mimeType).build()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        /** Resolving goes through the audio plugin and may have to wait for it to load. */
        const val RESOLVE_TIMEOUT_MS = 60_000
        val lookups: ExecutorService = Executors.newCachedThreadPool { task ->
            Thread(task, "stream-protocol").apply { isDaemon = true }
        }
    }
}

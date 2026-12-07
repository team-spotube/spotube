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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.spotube.core.audioplayer.crossfade.CrossfadeService
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The desktop player and [CrossfadeService] against real libVLC, at volume 0. Opt-in (it takes ~25 s
 * and needs libVLC): run with CROSSFADE_VLC_TEST=1. Caught libVLC reporting "playing" before the tail's
 * start offset shows in its position.
 */
class CrossfadeVlcTest {
    private fun wav(file: File, seconds: Int, hz: Double) {
        val rate = 44100
        val n = rate * seconds
        val data = java.io.ByteArrayOutputStream()
        for (i in 0 until n) {
            val v = (sin(2 * PI * hz * i / rate) * 8000).toInt()
            data.write(v and 0xff); data.write((v shr 8) and 0xff)
        }
        val pcm = data.toByteArray()
        val out = java.io.DataOutputStream(file.outputStream())
        fun le32(x: Int) { out.write(x and 0xff); out.write((x shr 8) and 0xff); out.write((x shr 16) and 0xff); out.write((x shr 24) and 0xff) }
        fun le16(x: Int) { out.write(x and 0xff); out.write((x shr 8) and 0xff) }
        out.writeBytes("RIFF"); le32(36 + pcm.size); out.writeBytes("WAVEfmt "); le32(16); le16(1); le16(1)
        le32(rate); le32(rate * 2); le16(2); le16(16); out.writeBytes("data"); le32(pcm.size); out.write(pcm); out.close()
    }

    @Test
    fun crossfadesIntoTheNextTrack() = runBlocking {
        if (System.getenv("CROSSFADE_VLC_TEST") == null) return@runBlocking
        runCatching { stopKoin() }
        startKoin { modules(module { factory { (tag: String?) -> Logger.withTag(tag ?: "test") } }) }
        val dir = File(System.getProperty("java.io.tmpdir"), "spotube-crossfade-test").apply { mkdirs() }
        val a = File(dir, "a.wav").also { wav(it, 20, 440.0) }
        val b = File(dir, "b.wav").also { wav(it, 20, 660.0) }
        val player = AudioPlayer(Any())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        CrossfadeService(player, object : UserSettingsSource {
            override val userSettings: StateFlow<UserSettings> = MutableStateFlow(UserSettings(crossfadeSeconds = 4))
        }, MutableStateFlow(false), scope = scope)
        player.setVolume(0f)
        player.load(listOf(
            MediaItem("A", "", "", 20.seconds, "", a.absolutePath),
            MediaItem("B", "", "", 20.seconds, "", b.absolutePath)), autoPlay = true, startPosition = 0)
        val start = System.currentTimeMillis()
        var switchedAtMs: Long? = null
        try {
            // 20 s tracks, 4 s fade: the fade starts at 16 s, so B must start well before A ends.
            while (switchedAtMs == null && System.currentTimeMillis() - start < 19_500) {
                delay(50)
                if (player.currentMediaItemFlow.value?.title == "B") switchedAtMs = System.currentTimeMillis() - start
            }
        } finally {
            scope.cancel()
            player.dispose()
            runCatching { stopKoin() }
        }
        val at = assertNotNull(switchedAtMs, "never crossfaded into B")
        assertTrue(at in 15_500L..18_000L, "crossfaded at $at ms, expected about 16 s")
    }
}

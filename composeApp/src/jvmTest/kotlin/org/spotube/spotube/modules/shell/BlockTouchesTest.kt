package org.spotube.spotube.modules.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class BlockTouchesTest {
    @Test
    fun aTapThatMovesStillClicks_andNothingBelowGetsIt() {
        var above = 0
        var below = 0
        val scene =
            ImageComposeScene(100, 100, Density(1f)) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { below++ })
                    Box(Modifier.fillMaxSize().blockTouchesBelow()) {
                        Box(Modifier.size(50.dp).clickable { above++ })
                    }
                }
            }

        fun tap(at: Float) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(at, at), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Move, Offset(at + 1, at + 1), type = PointerType.Touch)
            scene.sendPointerEvent(PointerEventType.Release, Offset(at + 1, at + 1), type = PointerType.Touch)
            scene.render()
        }
        try {
            scene.render()
            tap(20f) // on the button above
            tap(80f) // on the empty part, over the clickable below
        } finally {
            scene.close()
        }

        assertEquals(1, above)
        assertEquals(0, below)
    }
}

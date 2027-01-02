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

package org.spotube.spotube.modules.welcome

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jetbrains.skia.EncodedImageFormat
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.i18n.AppLocaleProvider
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.core.ui.component.LocalWindowControlsPlacement
import org.spotube.spotube.core.ui.component.WindowControlsPlacement
import org.spotube.spotube.core.ui.theming.SpotubeTheme
import org.spotube.spotube.modules.settings.SupportedLanguages
import org.spotube.spotube.modules.settings.Theme
import org.spotube.spotube.modules.settings.UserSettings
import java.io.File
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class WelcomeScreenLayoutTest {
    private val systemLocale = Locale.getDefault()

    @BeforeTest
    fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun cleanup() {
        Locale.setDefault(systemLocale)
        Dispatchers.resetMain()
    }

    /** A 48 dp three-button navigation bar, at the test's density of 2. */
    private val navigationBar =
        object : PlatformWindowInsets {
            override val navigationBars = PlatformInsets(bottom = 96)
            override val systemBars = navigationBars
        }

    /**
     * German step names used to be broken mid-word ("Willkomme-n") on phones, and the footer
     * button was drawn under Android's navigation bar.
     */
    @Test
    fun stepTabsKeepWholeWordsAndTheFooterClearsTheNavigationBar() {
        val output = File("build/reports/welcome").apply { mkdirs() }
        val viewModel = WelcomeViewModel(WelcomeRepository(Database(Paths())))
        try {
            for (language in listOf(SupportedLanguages.EN, SupportedLanguages.DE, SupportedLanguages.RU)) {
                for ((width, fontScale) in listOf(360 to 1f, 360 to 1.5f, 540 to 1f, 1000 to 1f)) {
                    val name = "${language.name}-$width-$fontScale"
                    ImageComposeScene(width * 2, 1560, Density(2f, fontScale)) {
                        AppLocaleProvider(language) {
                            CompositionLocalProvider(
                                LocalWindowControlsPlacement provides WindowControlsPlacement.Elsewhere,
                                LocalPlatformWindowInsets provides navigationBar,
                            ) {
                                SpotubeTheme(UserSettings(theme = Theme.DARK)) { WelcomeScreen(viewModel) }
                            }
                        }
                    }.use { scene ->
                        repeat(5) { scene.render(it * 100_000_000L) }
                        File(output, "$name.png").writeBytes(scene.render(1_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes)
                        val labels = runBlocking { welcomeStepLabels.map { getString(it) } }
                        val nodes = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
                        val primary = runBlocking { getString(welcomePrimaryLabels.first()) }
                        val footer = nodes.single { textLayout(it)?.layoutInput?.text?.text == primary }
                        assertTrue(footer.boundsInRoot.bottom <= 1560 - 96, "$name: footer at ${footer.boundsInRoot}")
                        val tabs =
                            nodes
                                .mapNotNull(::textLayout)
                                .filter { it.layoutInput.text.text in labels }
                        assertEquals(labels.toSet(), tabs.map { it.layoutInput.text.text }.toSet(), name)
                        tabs.forEach { assertTrue(!breaksAWord(it), "$name: ${it.layoutInput.text.text}") }
                    }
                }
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    private fun breaksAWord(layout: TextLayoutResult): Boolean {
        val text = layout.layoutInput.text.text
        return (0 until layout.lineCount - 1).any { line ->
            val end = layout.getLineEnd(line)
            !text[end - 1].isWhitespace() && !text[end].isWhitespace()
        }
    }

    private fun textLayout(node: SemanticsNode): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        return results.firstOrNull()
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}

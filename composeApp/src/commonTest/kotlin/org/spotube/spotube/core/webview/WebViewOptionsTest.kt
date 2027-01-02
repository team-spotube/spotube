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

package org.spotube.spotube.core.webview

import dev.nucleusframework.webview.web.WebContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.spotube.plugin_interfaces.host_apis.WebViewOptions
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.zipline.host_apis.RealWebViewAPI
import org.spotube.spotube.core.zipline.permissions.CookieDomainPolicy
import org.spotube.spotube.core.zipline.permissions.PublicSuffixList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class WebViewOptionsTest {
    private val controller = WebViewController(NavigationCommands())

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.api() =
        RealWebViewAPI(this, controller, pluginId = "plugin") {
            CookieDomainPolicy(emptyList(), PublicSuffixList.TopLevelOnly)
        }

    @Test
    fun withoutOptionsThePlatformDecides() =
        runTest {
            api().navigateTo(URL)
            testScheduler.advanceUntilIdle()
            assertEquals(WebContent.Url(URL), controller.getWebContent())
            assertEquals(WebViewOptions(), controller.options)
        }

    @Test
    fun lastOnlyForTheSessionThatAskedForThem() =
        runTest {
            val options = WebViewOptions(userAgent = DESKTOP, headers = mapOf("Accept-Language" to "zh-CN,zh;q=0.9", "Accept" to "text/html,*/*;q=0.8"), supportZoom = true)
            api().navigateTo(URL, options)
            testScheduler.advanceUntilIdle()
            assertEquals(options, controller.options)
            assertEquals(WebContent.Url(URL, options.headers), controller.getWebContent())

            controller.dispose(controller.currentSession)
            assertEquals(WebViewOptions(), controller.options)

            api().navigateToHTML("<p>", options)
            testScheduler.advanceUntilIdle()
            assertEquals(options, controller.options)

            controller.dispose(controller.currentSession)
            api().navigateToHTML("<p>")
            testScheduler.advanceUntilIdle()
            assertEquals(WebViewOptions(), controller.options)
        }

    @Test
    fun refusesUnsafeValuesBeforeOpeningAnything() =
        runTest {
            val badValues = listOf("a\r\nX: b", "a\nb", "a\u0000b", "caf\u00e9")
            val badNames =
                listOf("", "a b", "Accept\r\nX", "Cookie", "User-Agent", "Referer", "Authorization", "X-Requested-With", "X-HTTP-Method-Override")
            val bad =
                (badValues + listOf("", "  ", "a".repeat(513))).map { WebViewOptions(userAgent = it) } +
                    (badValues + listOf("", "a".repeat(129), "{}")).map { WebViewOptions(headers = mapOf("Accept" to it)) } +
                    badNames.map { WebViewOptions(headers = mapOf(it to "value")) } +
                    WebViewOptions(headers = mapOf("Accept" to "a", "accept" to "b"))
            bad.forEach { options ->
                assertFailsWith<IllegalArgumentException> { api().navigateTo(URL, options) }
                assertFailsWith<IllegalArgumentException> { api().navigateToHTML("<p>", options) }
            }
            testScheduler.advanceUntilIdle()
            assertNull(controller.getContent())
        }

    @Test
    fun secretsStayOutOfMessages() =
        runTest {
            val options = WebViewOptions(headers = mapOf("Accept" to "secret\n"))
            assertFalse("secret" in options.toString())
            val error = assertFailsWith<IllegalArgumentException> { api().navigateTo(URL, options) }
            assertFalse("secret" in error.message.orEmpty())
        }

    @Test
    fun aClosedPageReachesNeitherItsPluginNorTheNextOne() =
        runTest {
            api().navigateTo(URL)
            testScheduler.advanceUntilIdle()
            val old = controller.currentSession
            controller.emitPostMessage(old, "mine")
            assertEquals(listOf("mine"), controller.postMessagesFlow.replayCache)

            fun reportFromOldPage() {
                controller.emitPostMessage(old, "late")
                controller.emitUrlChange(old, "https://late.example/?token=1")
                controller.emitWebViewCreated(old)
            }
            controller.closeWebview()
            reportFromOldPage()
            api().navigateToHTML("<p>")
            testScheduler.advanceUntilIdle()
            reportFromOldPage()

            assertEquals(emptyList(), controller.postMessagesFlow.replayCache)
            assertEquals(emptyList(), controller.webviewCreatedFlow.replayCache)
            assertEquals("", controller.urlChangedFlow.value)
        }

    @Test
    fun openingTwiceKeepsTheFirstAndDoesNotCrash() =
        runTest {
            api().navigateTo(URL)
            api().navigateToHTML("<p>", WebViewOptions(userAgent = DESKTOP))
            testScheduler.advanceUntilIdle()
            assertEquals(WebContent.Url(URL), controller.getWebContent())
            assertEquals(WebViewOptions(), controller.options)
        }

    private companion object {
        const val URL = "https://y.qq.com/"
        const val DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36"
    }
}

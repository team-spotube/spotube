package org.spotube.spotube.core.ui.image

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import org.spotube.spotube.core.network.HttpClientFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ArtworkNetworkTest {
    @Test
    fun artworkUsesSharedKtorClientWithoutTakingOwnership() = runBlocking {
        val png = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", it)
        }.toByteArray()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/cover.png") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, png.size.toLong())
            exchange.responseBody.use { it.write(png) }
        }
        server.start()
        val clients = HttpClientFactory()
        val context = PlatformContext.INSTANCE
        val loader = ImageLoader.Builder(context)
            .components { add(KtorNetworkFetcherFactory(httpClient = { clients.default })) }
            .build()
        try {
            val url = "http://127.0.0.1:${server.address.port}/cover.png"
            assertIs<SuccessResult>(loader.execute(ImageRequest.Builder(context).data(url).build()))
            loader.shutdown()
            assertEquals(200, clients.default.get(url).status.value)
        } finally {
            loader.shutdown()
            clients.close()
            server.stop(0)
        }
    }
}

package org.spotube.spotube.modules.plugin

import co.touchlab.kermit.Logger
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.paths.Paths
import org.spotube.spotube.core.zipline.permissions.PublicSuffixListRepository
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BundledPluginTest {
    @Test
    fun installsOnceAndUpgradesButNeverBringsARemovedPluginBack() {
        assertTrue(shouldInstallBundled("0.2.2", offered = null, installed = null))
        assertTrue(shouldInstallBundled("0.3.0", offered = "0.2.2", installed = "0.2.2"))
        assertFalse(shouldInstallBundled("0.2.2", offered = "0.2.2", installed = null)) // removed
        assertFalse(shouldInstallBundled("0.3.0", offered = "0.2.2", installed = null)) // removed
        assertFalse(shouldInstallBundled("0.2.2", offered = null, installed = "0.4.0")) // updated since
    }

    @Test
    fun aFreshAppGetsTheShippedPlugin() {
        // The app's data goes to a throwaway home, never to the real one of whoever runs the test.
        val realHome = System.getProperty("user.home")
        System.setProperty("user.home", Files.createTempDirectory("spotube-home").toString())
        val paths = Paths()
        startKoin {
            modules(
                module {
                    factory { (tag: String?) -> Logger.withTag(tag ?: "test") }
                    single { PublicSuffixListRepository.create(paths, HttpClientFactory()) }
                },
            )
        }
        try {
            runBlocking {
                val database = Database(paths)
                val manager = PluginManager(database, paths, HttpClientFactory())
                BundledPluginInstaller(manager, database)
                val installed = withTimeout(60_000) { manager.state.map { it.bundledPlugin }.filterNotNull().first() }
                assertEquals("YouTube Music", installed.name)
                assertTrue(FileSystem.SYSTEM.exists(manager.pluginsDirPath / installed.id / "manifest.zipline.json"))
            }
        } finally {
            stopKoin()
            System.setProperty("user.home", realHome)
        }
    }
}

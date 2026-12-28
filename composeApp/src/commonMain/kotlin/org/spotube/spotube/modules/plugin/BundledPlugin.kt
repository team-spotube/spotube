package org.spotube.spotube.modules.plugin

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.swiftzer.semver.SemVer
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.db.DatabaseKeys
import spotube.composeapp.generated.resources.Res
import kotlin.coroutines.cancellation.CancellationException

/**
 * The YouTube Music plugin shipped inside the app, built from [BUNDLED_PLUGIN_REPOSITORY]. Raise the
 * plugin's version when replacing the file, or devices that already have it keep the old build.
 */
internal const val BUNDLED_PLUGIN_FILE = "files/youtube-music.smplug"
internal const val BUNDLED_PLUGIN_REPOSITORY = "https://github.com/ejjat0909/spotube-plugin-youtube-music"

/** The bundled plugin's card in Discover. GitHub's topic search leaves forks out, so it is listed here. */
internal val BUNDLED_PLUGIN_REPO =
    GitHubRepo(
        id = -1,
        fullName = "ejjat0909/spotube-plugin-youtube-music",
        htmlUrl = BUNDLED_PLUGIN_REPOSITORY,
        owner = GitHubOwner(login = "ejjat0909", avatarUrl = "https://github.com/ejjat0909.png"),
    )

val PluginManagerStates.bundledPlugin: PluginEntry?
    get() = (this as? PluginManagerStates.Data)?.plugins?.firstOrNull { it.repository == BUNDLED_PLUGIN_REPOSITORY }

/**
 * [offered] is the bundled version an earlier launch already dealt with, [installed] the version on
 * this device.
 */
internal fun shouldInstallBundled(bundled: String, offered: String?, installed: String?): Boolean =
    when {
        offered == bundled -> false
        // Offered before and gone now: the user removed it, so leave it removed.
        installed == null -> offered == null
        else -> runCatching { SemVer.parse(bundled) > SemVer.parse(installed) }.getOrDefault(false)
    }

/**
 * Installs the bundled plugin at launch, without the permission review: it is part of the app. It is
 * not selected, so nobody's music source changes until they log in with it.
 */
class BundledPluginInstaller(
    private val pluginManager: PluginManager,
    private val database: Database,
) {
    private val logger = Logger.withTag("BundledPlugin")

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                install()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.e(e) { "Failed to install the bundled plugin" }
            }
        }
    }

    @OptIn(ExperimentalResourceApi::class)
    private suspend fun install() {
        val bytes = Res.readBytes(BUNDLED_PLUGIN_FILE)
        val bundled = pluginManager.readPluginEntry(bytes)
        val offered = database.settingsDataStore.data.first()[DatabaseKeys.BUNDLED_PLUGIN_VERSION_KEY]
        if (offered == bundled.version) return

        val installed =
            pluginManager.state
                .filterIsInstance<PluginManagerStates.Data>()
                .first()
                .plugins
                .firstOrNull { it.id == bundled.id }
        if (shouldInstallBundled(bundled.version, offered, installed?.version)) {
            pluginManager.addPluginFromByteArray(bytes, allowReplacingInstalled = true)
        }
        database.settingsDataStore.updateData { preferences ->
            preferences.toMutablePreferences().apply { this[DatabaseKeys.BUNDLED_PLUGIN_VERSION_KEY] = bundled.version }
        }
    }
}

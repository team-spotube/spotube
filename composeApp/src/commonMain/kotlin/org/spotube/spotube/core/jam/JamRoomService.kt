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

package org.spotube.spotube.core.jam

import co.touchlab.kermit.Logger
import org.spotube.spotube.core.diagnostics.Breadcrumbs
import org.spotube.plugin_interfaces.plugin_apis.audio.StreamProtocol
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.Thumbnail
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueCollectionEntry
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.settings.UserSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.jam_error_invalid_code
import spotube.composeapp.generated.resources.jam_error_no_server
import kotlin.random.Random

/**
 * A jam room: one shared list of songs that everyone in it can add to, and everyone
 * listens to on their own.
 *
 * - The host owns the list and broadcasts it ([JamQueue], retained by the room server for
 *   late joiners). A guest's add/remove goes to the host as a [JamCommand]; the host
 *   stamps the sender (the server's word, not the sender's), assigns each song an
 *   `entryId` and applies it: anyone removes the songs they added, the host any song
 *   ([applyRoomCommand]). The server needs no knowledge of any of this.
 * - Playback is personal. Playing from the room ([playFromRoom]) loads the list into this
 *   device's own player queue; nothing about what anyone hears crosses the wire, so a
 *   room costs one frame per list change, not per second.
 * - While this device plays the room's list, later changes follow into its queue: new
 *   songs are appended, removed ones dropped. A removed song that is playing is left to
 *   finish ([orphan]); "loop one" is lifted for it so the player moves on afterwards
 *   ([loopWhileRemovedSongPlays]).
 * - A host can promote co-hosts (kept with the list); they remove any song or person and name
 *   co-hosts, by asking the host's app. A leaving host can name the next host ([leaveRoom]); the
 *   server's own pick is the longest-connected guest. The retained list carries over either way.
 *   Adds and removes sent while nobody hosts are lost.
 */
class JamRoomService(
    private val jamClient: JamRoomClient,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val settingsRepository: UserSettingsStore) {
    private val log = Logger.withTag("JamRoomService")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _role = MutableStateFlow<JamRole?>(null)
    val role: StateFlow<JamRole?> = _role.asStateFlow()

    private val _participants = MutableStateFlow<List<JamParticipant>>(emptyList())
    val participants: StateFlow<List<JamParticipant>> = _participants.asStateFlow()

    private val _roomCode = MutableStateFlow<String?>(null)
    val roomCode: StateFlow<String?> = _roomCode.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError: StateFlow<String?> = _connectionError.asStateFlow()

    private val _roomItems = MutableStateFlow<List<JamMediaItem>>(emptyList())

    /** Every song in the room, in order. */
    val roomItems: StateFlow<List<JamMediaItem>> = _roomItems.asStateFlow()

    private val _coHosts = MutableStateFlow<Set<String>>(emptySet())

    /** Participants the host promoted; they can do what the host can (remove any song or person, name co-hosts). */
    val coHosts: StateFlow<Set<String>> = _coHosts.asStateFlow()

    private val _hostId = MutableStateFlow<String?>(null)

    private var localDisplayName: String = ""

    /** Display name of the local participant. */
    val participantDisplayName: String
        get() = localDisplayName

    /** Stable id of the local participant (stamped on songs this device adds). */
    val participantClientId: String
        get() = jamClient.selfId.orEmpty()

    private var roleJob: Job? = null
    private var leaving = false
    /** Joining or in a room: room events apply (some arrive before join returns). */
    private var inRoom = false
    /** A list frame arrived while joining; it is newer than the welcome's snapshot. */
    private var queueSeen = false
    private val publishRequests = Channel<Unit>(Channel.CONFLATED)

    // Mirroring the room's list into this device's player queue (all guarded by playMutex).
    private val playMutex = Mutex()
    /** The room whose list this device's queue follows; null when it plays something else. */
    private var mirroredRoom: String? = null
    /** The list as last pushed into the player queue. */
    private var synced: List<JamMediaItem> = emptyList()
    /** The song playing right now that the room has since dropped; finishes, then goes. */
    private var orphan: QueueEntry? = null
    private var loopBeforeOrphan: LoopState? = null

    init {
        jamClient.isConnected
            .onEach { _isConnected.value = it }
            .launchIn(scope)
        jamClient.connectionError
            .onEach { _connectionError.value = it }
            .launchIn(scope)
        jamClient.events
            .onEach { onEvent(it) }
            .launchIn(scope)
        combine(_roomItems, audioPlayerQueue.currentCollectionEntryFlow, _roomCode) { _, _, _ -> }
            .conflate()
            .onEach {
                audioPlayerQueue.setEndlessPlaybackSuppressed(isMirroring())
                // The player publishes a freshly loaded queue a moment after load() returns.
                delay(RECONCILE_SETTLE_MS)
                reconcile()
            }
            .launchIn(scope)
        combine(audioPlayerQueue.currentQueueEntryFlow, audioPlayer.playerStateFlow, ::Pair)
            .onEach { (current, state) -> releaseOrphan(current, state) }
            .launchIn(scope)
    }

    // ---------- Session lifecycle ----------

    suspend fun createRoom(): Result<String> {
        val serverUrl = serverUrl() ?: return Result.failure(IllegalStateException(getString(Res.string.jam_error_no_server)))
        val deviceKey = deviceKey()
        localDisplayName = participantName(deviceKey)
        enter()

        // A fresh code is almost never taken; retry the rare collision with another one.
        var result: Result<JamRoomEvent.Welcome>
        var code: String
        var attempts = 0
        do {
            code = JamRoomCode.generate()
            result = jamClient.connect(
                serverUrl, code, jamParticipantKey(deviceKey, code), localDisplayName, create = true,
                deviceDigest = jamDeviceDigest(code))
            val taken = (result.exceptionOrNull() as? JamRoomException)?.code == "room_taken"
        } while (taken && ++attempts < CREATE_ATTEMPTS)

        val welcome = result.getOrElse {
            inRoom = false
            noteJamFailure("Could not create Jam", it)
            return Result.failure(it)
        }
        start(code, welcome)
        Breadcrumbs.action("Created Jam")
        return Result.success(code)
    }

    suspend fun joinRoom(code: String): Result<Unit> {
        val serverUrl = serverUrl() ?: return Result.failure(IllegalStateException(getString(Res.string.jam_error_no_server)))
        val normalized = JamRoomCode.normalize(code)
        if (!JamRoomCode.isValid(normalized)) {
            return Result.failure(IllegalArgumentException(getString(Res.string.jam_error_invalid_code)))
        }
        val deviceKey = deviceKey()
        localDisplayName = participantName(deviceKey)
        enter()

        val welcome = jamClient.connect(
            serverUrl, normalized, jamParticipantKey(deviceKey, normalized), localDisplayName, create = false,
            deviceDigest = jamDeviceDigest(normalized))
            .getOrElse {
                inRoom = false
                noteJamFailure("Could not join Jam", it)
                return Result.failure(it)
            }
        start(normalized, welcome)
        Breadcrumbs.action("Joined Jam", "participants" to welcome.participants.size)
        return Result.success(Unit)
    }

    private fun noteJamFailure(event: String, error: Throwable) = Breadcrumbs.action(event,
        "reason" to ((error as? JamRoomException)?.code ?: error::class.simpleName))

    /**
     * Leaves the room. A host can name who takes over ([nextHost], a participant id); without it
     * (or on a server that can't do it) the server picks the longest-connected listener.
     */
    suspend fun leaveRoom(nextHost: String? = null) {
        if (nextHost != null && _role.value == JamRole.Host && nextHost != participantClientId) handOver(nextHost)
        if (inRoom) Breadcrumbs.action("Left Jam")
        leaving = true
        jamClient.disconnect()
        reset()
    }

    /** Sends the latest list, asks the server to make [target] host and waits briefly for it to confirm. */
    private suspend fun handOver(target: String) {
        jamClient.sendQueue(JamQueue(_roomItems.value, _coHosts.value.toList()))
        jamClient.transferHost(target)
        withTimeoutOrNull(HANDOVER_WAIT_MS) { _hostId.first { it == target } }
    }

    private fun enter() {
        inRoom = true
        queueSeen = false
        _roomItems.value = emptyList()
        _coHosts.value = emptySet()
    }

    private suspend fun start(code: String, welcome: JamRoomEvent.Welcome) {
        leaving = false
        _roomCode.value = code
        _connectionError.value = null
        persistLastCode(code)
        onWelcome(welcome, applyQueue = !queueSeen)
    }

    private suspend fun reset() {
        inRoom = false
        queueSeen = false
        playMutex.withLock {
            mirroredRoom = null
            dropOrphanState()
            synced = emptyList()
        }
        audioPlayerQueue.setEndlessPlaybackSuppressed(false)
        roleJob?.cancel()
        roleJob = null
        _role.value = null
        _roomCode.value = null
        _participants.value = emptyList()
        _roomItems.value = emptyList()
        _coHosts.value = emptySet()
        _hostId.value = null
        _isConnected.value = false
    }

    // ---------- The shared list ----------

    /** Adds songs to the room's list: the host applies them, a guest asks the host. */
    fun addTracks(tracks: List<MetadataTrack>) {
        val items = tracks.map { JamMediaItem.fromTrack(it) }
        if (items.isEmpty() || !inRoom) return
        send(JamCommand.Add(items))
    }

    /** Removes a song from the room's list; only the one who added it, or the host, succeeds. */
    fun removeItem(entryId: String) {
        if (!inRoom) return
        send(JamCommand.Remove(listOf(entryId)))
    }

    /** Whether the local participant may remove [item]. */
    fun canRemove(item: JamMediaItem): Boolean =
        canModerate() || (item.addedBy.isNotBlank() && item.addedBy == participantClientId)

    /** The local participant is the host or a co-host. */
    fun canModerate(): Boolean = _role.value == JamRole.Host || participantClientId in _coHosts.value

    private fun send(command: JamCommand) {
        if (_role.value == JamRole.Host) hostApply(command, participantClientId)
        else jamClient.sendCommand(command)
    }

    private fun hostApply(command: JamCommand, from: String) {
        val me = participantClientId
        when (command) {
            is JamCommand.Add, is JamCommand.Remove -> {
                var changed = false
                _roomItems.update { items ->
                    applyRoomCommand(items, command, from, me, ::newEntryId, _coHosts.value)
                        ?.also { changed = true } ?: items
                }
                if (changed) publishRequests.trySend(Unit)
            }
            is JamCommand.SetCoHost -> applyCoHostCommand(_coHosts.value, command, from, me)?.let {
                _coHosts.value = it
                publishRequests.trySend(Unit)
            }
            // The server only lets the host remove people, so a co-host's request is carried out here.
            is JamCommand.Kick -> if (isHostLike(from, me, _coHosts.value) && command.target != me && command.target != from) {
                jamClient.kick(command.target, command.ban)
                if (command.target in _coHosts.value) {
                    _coHosts.update { it - command.target }
                    publishRequests.trySend(Unit)
                }
            }
        }
    }

    /** The host's broadcasts, at most one a second (the server's budget for list frames). */
    private suspend fun runHost() {
        for (request in publishRequests) {
            jamClient.sendQueue(JamQueue(_roomItems.value, _coHosts.value.toList()))
            delay(QUEUE_MIN_GAP_MS)
        }
    }

    // ---------- Personal playback ----------

    /** Plays the room's list on this device, starting at [index]. Nobody else's player moves. */
    suspend fun playFromRoom(index: Int) = playMutex.withLock {
        val items = _roomItems.value
        if (!inRoom || index !in items.indices) return@withLock
        dropOrphanState()
        mirroredRoom = _roomCode.value
        synced = items
        audioPlayerQueue.setEndlessPlaybackSuppressed(true)
        audioPlayerQueue.load(
            items.map { it.toQueueEntry() },
            autoPlay = true,
            startPosition = index,
            collectionEntry = QueueCollectionEntry.Jam)
    }

    private fun isMirroring(): Boolean =
        inRoom && mirroredRoom != null && mirroredRoom == _roomCode.value &&
            audioPlayerQueue.currentCollectionEntryFlow.value == QueueCollectionEntry.Jam

    /** Follows the room's list changes into this device's queue. */
    private suspend fun reconcile() = playMutex.withLock {
        if (!isMirroring()) return@withLock
        val items = _roomItems.value
        val change = diffRoomItems(synced, items)
        synced = items
        if (change.added.isNotEmpty()) {
            audioPlayerQueue.addAllToQueue(change.added.map { it.toQueueEntry() }, QueueCollectionEntry.Jam)
        }
        val current = audioPlayerQueue.currentQueueEntryFlow.value
        for (item in change.removed) {
            val entry = item.toQueueEntry()
            if (orphan == null && current != null && current.jamKey() == entry.jamKey()) {
                // Heard to the end by whoever is playing it.
                orphan = current
                loopBeforeOrphan = audioPlayer.loopStateFlow.value
            } else {
                audioPlayerQueue.removeFromQueue(entry)
            }
        }
        if (orphan != null) {
            val want = loopWhileRemovedSongPlays(loopBeforeOrphan ?: LoopState.NONE, roomIsEmpty = items.isEmpty())
            if (audioPlayer.loopStateFlow.value != want) audioPlayer.loop(want)
        }
    }

    /** Once the removed song is over (the player moved on, or ended), takes it out of the queue. */
    private suspend fun releaseOrphan(current: QueueEntry?, state: PlayerState) = playMutex.withLock {
        val gone = orphan ?: return@withLock
        val moved = current == null || current.jamKey() != gone.jamKey()
        if (!moved && state != PlayerState.COMPLETED) return@withLock
        if (!moved && audioPlayerQueue.queueFlow.value.size <= 1) audioPlayerQueue.clear()
        else audioPlayerQueue.removeFromQueue(gone)
        dropOrphanState()
    }

    private suspend fun dropOrphanState() {
        loopBeforeOrphan?.let { if (audioPlayer.loopStateFlow.value != it) audioPlayer.loop(it) }
        loopBeforeOrphan = null
        orphan = null
    }

    // ---------- Room events ----------

    private suspend fun onEvent(event: JamRoomEvent) {
        if (!inRoom) return
        when (event) {
            is JamRoomEvent.Welcome -> onWelcome(event, applyQueue = true)
            is JamRoomEvent.Presence -> onMembership(event.host, event.participants)
            is JamRoomEvent.Queue -> {
                queueSeen = true
                if (_role.value != JamRole.Host) applyQueue(event.queue)
            }
            // [JamRoomEvent.Command.from] is the server's word for who sent it; the body is the sender's.
            is JamRoomEvent.Command -> if (_role.value == JamRole.Host) hostApply(event.command, event.from)
            is JamRoomEvent.Closed -> {
                log.i { "Left jam room: ${event.code}" }
                Breadcrumbs.action("Jam closed", "reason" to event.code)
                reset()
                _connectionError.value = event.message
            }
        }
    }

    /** First join and every reconnect: the server's view of the room replaces ours (a host's own list wins). */
    private fun onWelcome(welcome: JamRoomEvent.Welcome, applyQueue: Boolean) {
        if (_role.value == JamRole.Host && welcome.host == jamClient.selfId) {
            publishRequests.trySend(Unit)
        } else if (applyQueue) {
            applyQueue(welcome.queue ?: JamQueue(emptyList()))
        }
        onMembership(welcome.host, welcome.participants, force = true)
    }

    private fun applyQueue(queue: JamQueue) {
        // From a peer: unusable items are dropped, the rest made safe to load.
        _roomItems.value = queue.items.asSequence()
            .mapNotNull { it.sanitized() }
            .filter { it.entryId.isNotBlank() }
            .take(MAX_ROOM_ITEMS)
            .toList()
        _coHosts.value = queue.coHosts.asSequence()
            .filter { it.isNotBlank() }
            .map { it.take(MAX_ID_LENGTH) }
            .take(MAX_CO_HOSTS)
            .toSet()
    }

    private fun onMembership(host: String?, participants: List<JamParticipant>, force: Boolean = false) {
        _participants.value = participants
        _hostId.value = host
        val role = if (host != null && host == jamClient.selfId) JamRole.Host else JamRole.Guest
        if (role == _role.value && !force) return
        log.i { "Jam role: ${_role.value} -> $role" }
        _role.value = role
        roleJob?.cancel()
        roleJob = if (role == JamRole.Host) scope.launch { runHost() } else null
    }

    // ---------- Moderation (host) ----------

    // The host acts at once; a co-host asks the host's app, which checks it again.

    suspend fun kickParticipant(participantId: String) {
        if (canModerate()) send(JamCommand.Kick(participantId, ban = false))
    }

    suspend fun banParticipant(participantId: String) {
        if (canModerate()) send(JamCommand.Kick(participantId, ban = true))
    }

    fun setCoHost(participantId: String, on: Boolean) {
        if (canModerate()) send(JamCommand.SetCoHost(participantId, on))
    }

    // ---------- Helpers ----------

    private fun serverUrl(): String? =
        settingsRepository.userSettings.value.jamServerUrl.trim().ifBlank { null }

    private suspend fun participantName(deviceKey: String): String =
        JamNames.normalize(settingsRepository.userSettings.value.jamParticipantName)
            .take(JamNames.MAX_LENGTH)
            .ifBlank { JamNames.generate(deviceKey) }

    /** The name this device gets when the user hasn't picked one; the same every time. */
    suspend fun defaultParticipantName(): String = JamNames.generate(deviceKey())

    /** Saves the user's own name; blank goes back to [defaultParticipantName]. */
    suspend fun setParticipantName(name: String) {
        val settings = settingsRepository.userSettings.value
        settingsRepository.updateSettings(
            settings.copy(jamParticipantName = JamNames.normalize(name).take(JamNames.MAX_LENGTH)))
    }

    /** This install's jam secret, created on first use. */
    private suspend fun deviceKey(): String {
        val settings = settingsRepository.userSettings.value
        if (settings.jamDeviceKey.isNotBlank()) return settings.jamDeviceKey
        val generated = JamRoomCode.newClientKey()
        runCatching { settingsRepository.updateSettings(settings.copy(jamDeviceKey = generated)) }
            .onFailure { log.w(it) { "Failed to save the jam device key" } }
        return generated
    }

    private fun persistLastCode(code: String) {
        scope.launch {
            runCatching {
                val settings = settingsRepository.userSettings.value
                if (settings.lastJamCode != code) {
                    settingsRepository.updateSettings(settings.copy(lastJamCode = code))
                }
            }
        }
    }

    private fun newEntryId(): String = Random.nextLong().toULong().toString(36)

    private fun JamMediaItem.toQueueEntry(): QueueEntry = when {
        trackId.isNotBlank() -> QueueEntry.StreamingTrack(
            track = MetadataTrack(
                id = trackId,
                title = title,
                durationMs = durationMs,
                trackNumber = null,
                discNumber = null,
                artists = listOf(
                    MetadataArtist.Basic(id = "", name = artist, thumbnails = emptyList(), externalUri = null)
                ),
                album = null,
                // Keep the cover art flowing to participants — the wire carries it
                // as coverUrl, so mirror it back into the reconstructed thumbnails.
                thumbnails = coverUrl.takeIf { it.isNotBlank() }
                    ?.let { url -> listOf(Thumbnail(url = url, width = 0, height = 0)) },
                explicit = null,
                popularity = null,
                isrcCode = null,
                externalUri = null),
            url = "",
            protocol = runCatching { StreamProtocol.valueOf(protocol.ifBlank { "PROGRESSIVE" }) }
                .getOrDefault(StreamProtocol.PROGRESSIVE),
            addedBy = addedBy)

        else -> QueueEntry.LocalTrack(
            name = title,
            artists = artist.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            duration = durationMs,
            album = album.ifBlank { null },
            coverBytes = null,
            url = url,
            addedBy = addedBy)
    }

    companion object {
        private const val CREATE_ATTEMPTS = 3
        /** Keeps the host under the server's budget for list frames (see `src/protocol.ts` in the jam-server repository). */
        private const val QUEUE_MIN_GAP_MS = 1_000L
        private const val HANDOVER_WAIT_MS = 3_000L
        private const val RECONCILE_SETTLE_MS = 400L
    }
}

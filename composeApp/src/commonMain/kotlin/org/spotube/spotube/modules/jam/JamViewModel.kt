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

package org.spotube.spotube.modules.jam

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.snapshotFlow
import org.spotube.spotube.PlatformType
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.LoopState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.jam.JamMediaItem
import org.spotube.spotube.core.jam.JamParticipant
import org.spotube.spotube.core.jam.jamKey
import org.spotube.spotube.core.jam.JamRole
import org.spotube.spotube.core.jam.JamRoomCode
import org.spotube.spotube.core.jam.JamRoomService
import org.spotube.spotube.core.share.ShareService
import org.spotube.spotube.getPlatform
import org.spotube.spotube.modules.settings.SettingsProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import org.spotube.spotube.core.i18n.getString
import spotube.composeapp.generated.resources.*

enum class JamSetupMode { Create, Join }

data class JamParticipantUi(
    val id: String,
    val displayName: String,
    val initial: String,
    val isHost: Boolean,
    val canModerate: Boolean,
    val isYou: Boolean = false,
    val isCoHost: Boolean = false,
    val menuExpanded: Boolean = false
)

/** How this device plays the room's songs (a personal choice). */
enum class JamPlayMode { LoopOne, PlayAll, Shuffle }

/** One song of the room's shared list. */
data class JamQueueItemUi(
    val entryId: String,
    val index: Int,
    val title: String,
    val artist: String,
    /** Who added it (empty when they've left). */
    val addedBy: String,
    /** This device is playing it now. */
    val isCurrent: Boolean,
    /** Added by the user, or the user is a host or co-host. */
    val canRemove: Boolean
)

data class JamUiState(
    val isActive: Boolean = false,
    val isConnected: Boolean = false,
    val role: JamRole? = null,
    val participants: List<JamParticipantUi> = emptyList(),
    val roomCode: String? = null,
    val serverHost: String = "",
    val serverConfigured: Boolean = false,
    val error: String? = null,
    val setupMode: JamSetupMode = JamSetupMode.Create,
    val codeInput: TextFieldState = TextFieldState(),
    val canCreate: Boolean = false,
    val canJoin: Boolean = false,
    val isBusy: Boolean = false,
    val isLeaving: Boolean = false,
    val isHost: Boolean = false,
    /** A host leaving picks who takes over; true while that choice is open. */
    val showLeaveChoice: Boolean = false,
    /** Every song in the room. */
    val queue: List<JamQueueItemUi> = emptyList(),
    /** Null when neither loop nor shuffle is on. */
    val playMode: JamPlayMode? = null,
    val supportsNativeShare: Boolean = false,
    val codeCopied: Boolean = false,
    /** The name the user picked (blank when they haven't). */
    val customName: String = "",
    /** This device's generated name, used when [customName] is blank. */
    val defaultName: String = ""
)

class JamViewModel(
    private val jamRoomService: JamRoomService,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val shareService: ShareService,
    private val settingsProvider: SettingsProvider
) : ViewModel() {

    private val _localError = MutableStateFlow<String?>(null)
    private val setupMode = MutableStateFlow(JamSetupMode.Create)
    private val isBusy = MutableStateFlow(false)
    private val isLeaving = MutableStateFlow(false)
    private val codeCopied = MutableStateFlow(false)
    private val codeInput = TextFieldState()
    private var copyFeedbackJob: Job? = null
    private val participantMenu = MutableStateFlow<String?>(null)
    private val defaultName = MutableStateFlow("")
    private val leaveChoice = MutableStateFlow(false)

    val supportsNativeShare: Boolean =
        getPlatform().type == PlatformType.Android || getPlatform().type == PlatformType.IOS

    val uiState: StateFlow<JamUiState> = combine(
        jamRoomService.role,
        jamRoomService.participants,
        jamRoomService.isConnected,
        jamRoomService.roomCode,
        jamRoomService.connectionError,
        settingsProvider.settingsState,
        _localError,
        setupMode,
        isBusy,
        codeCopied,
        snapshotFlow { codeInput.text.toString() },
        participantMenu,
        isLeaving,
        defaultName,
        jamRoomService.roomItems,
        audioPlayerQueue.currentQueueEntryFlow,
        audioPlayer.loopStateFlow,
        audioPlayer.shuffleModeFlow,
        jamRoomService.coHosts,
        leaveChoice
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val role = values[0] as JamRole?

        @Suppress("UNCHECKED_CAST")
        val participants = values[1] as List<JamParticipant>
        val isConnected = values[2] as Boolean
        val roomCode = values[3] as String?
        val connectionError = values[4] as String?
        val settings = values[5] as? org.spotube.spotube.modules.settings.UserSettings
        val localError = values[6] as String?
        val busy = values[8] as Boolean
        val serverConfigured = !settings?.jamServerUrl.isNullOrBlank()

        @Suppress("UNCHECKED_CAST")
        val roomItems = values[14] as List<JamMediaItem>
        val currentEntry = values[15] as QueueEntry?
        @Suppress("UNCHECKED_CAST")
        val coHosts = values[18] as Set<String>
        val me = jamRoomService.participantClientId
        val canModerate = role == JamRole.Host || me in coHosts
        val shownQueue = jamQueueItems(roomItems, currentEntry, participants, me, canModerate)

        JamUiState(
            isActive = role != null,
            isConnected = isConnected,
            role = role,
            participants = participants.sortedByDescending { it.isHost }.map { participant ->
                JamParticipantUi(
                    id = participant.id,
                    displayName = participant.displayName,
                    initial = participant.displayName.firstOrNull()?.uppercase() ?: "?",
                    isHost = participant.isHost,
                    canModerate = canModerate && !participant.isHost && participant.id != me,
                    isYou = participant.id == me,
                    isCoHost = participant.id in coHosts,
                    menuExpanded = values[11] == participant.id
                )
            },
            roomCode = roomCode,
            serverHost = settings?.jamServerUrl.orEmpty()
                .substringAfter("://").substringBefore('/'),
            serverConfigured = serverConfigured,
            error = localError ?: connectionError,
            setupMode = values[7] as JamSetupMode,
            isBusy = busy,
            isLeaving = values[12] as Boolean,
            codeCopied = values[9] as Boolean,
            codeInput = codeInput,
            canCreate = serverConfigured,
            canJoin = serverConfigured &&
                    JamRoomCode.isValid(JamRoomCode.normalize(values[10] as String)),
            isHost = role == JamRole.Host,
            showLeaveChoice = values[19] as Boolean,
            queue = shownQueue,
            playMode = jamPlayMode(values[16] as LoopState, values[17] as Boolean),
            supportsNativeShare = supportsNativeShare,
            customName = settings?.jamParticipantName.orEmpty(),
            defaultName = values[13] as String
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        JamUiState(codeInput = codeInput)
    )

    init {
        viewModelScope.launch { defaultName.value = jamRoomService.defaultParticipantName() }
    }

    /** Plays the room's songs on this device from [index]; nobody else's player moves. */
    fun play(index: Int) {
        viewModelScope.launch { jamRoomService.playFromRoom(index) }
    }

    fun removeSong(entryId: String) = jamRoomService.removeItem(entryId)

    fun setPlayMode(mode: JamPlayMode) {
        viewModelScope.launch {
            audioPlayer.shuffle(mode == JamPlayMode.Shuffle)
            audioPlayer.loop(if (mode == JamPlayMode.LoopOne) LoopState.ONE else LoopState.ALL)
        }
    }

    fun setParticipantName(name: String) {
        viewModelScope.launch { jamRoomService.setParticipantName(name) }
    }

    // ---------- Session lifecycle ----------

    fun createSession() {
        if (isBusy.value) return
        isBusy.value = true
        viewModelScope.launch {
            try {
                jamRoomService.createRoom()
                    .onFailure { e ->
                        _localError.value = e.message ?: getString(Res.string.jam_error_create)
                    }
                    .onSuccess { _localError.value = null }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun selectSetupMode(mode: JamSetupMode) {
        setupMode.value = mode
        _localError.value = null
    }

    fun joinSession() = joinWithCode(codeInput.text.toString())

    fun onCodeCopied() {
        copyFeedbackJob?.cancel()
        copyFeedbackJob = viewModelScope.launch {
            codeCopied.value = true
            delay(2_000)
            codeCopied.value = false
        }
    }

    fun joinWithCode(input: String) {
        if (isBusy.value) return
        val code = JamRoomCode.normalize(input)
        if (!JamRoomCode.isValid(code)) {
            viewModelScope.launch {
                _localError.value = getString(Res.string.jam_error_invalid_code)
            }
            return
        }
        isBusy.value = true
        viewModelScope.launch {
            try {
                jamRoomService.joinRoom(code)
                    .onFailure { e ->
                        _localError.value = e.message ?: getString(Res.string.jam_error_join)
                    }
                    .onSuccess { _localError.value = null }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun shareRoomCode() {
        val code = uiState.value.roomCode ?: return
        viewModelScope.launch {
            shareService.share(
                getString(Res.string.jam_share_message, code),
                getString(Res.string.jam_screen_title)
            )
        }
    }

    /** A host with company picks who takes over first; anyone else just leaves. */
    fun leave() {
        val state = uiState.value
        if (state.isHost && state.participants.size > 1) leaveChoice.value = true else leaveNow(null)
    }

    fun dismissLeaveChoice() {
        leaveChoice.value = false
    }

    /** Leaves; a host can name who becomes host ([nextHost]), otherwise the server picks. */
    fun leaveNow(nextHost: String?) {
        leaveChoice.value = false
        if (isLeaving.value) return
        isLeaving.value = true
        viewModelScope.launch {
            try {
                jamRoomService.leaveRoom(nextHost)
                _localError.value = null
            } finally {
                isLeaving.value = false
            }
        }
    }

    fun clearError() {
        _localError.value = null
    }

    // ---------- Host moderation ----------

    fun kickParticipant(participantId: String) {
        participantMenu.value = null
        viewModelScope.launch { jamRoomService.kickParticipant(participantId) }
    }

    fun banParticipant(participantId: String) {
        participantMenu.value = null
        viewModelScope.launch { jamRoomService.banParticipant(participantId) }
    }

    fun setCoHost(participantId: String, on: Boolean) {
        participantMenu.value = null
        jamRoomService.setCoHost(participantId, on)
    }

    fun showParticipantMenu(participantId: String?) {
        participantMenu.value = participantId
    }
}

/** Every song of the room, with who added it, whether this device is playing it now, and whether the user may remove it ([canRemoveAny]: host or co-host). */
internal fun jamQueueItems(
    items: List<JamMediaItem>,
    current: QueueEntry?,
    participants: List<JamParticipant>,
    selfId: String,
    canRemoveAny: Boolean
): List<JamQueueItemUi> {
    val names = participants.associate { it.id to it.displayName }
    val currentKey = current?.jamKey()
    var currentMarked = false
    return items.mapIndexed { index, item ->
        val isCurrent = !currentMarked && currentKey != null && item.jamKey() == currentKey
        if (isCurrent) currentMarked = true
        JamQueueItemUi(
            entryId = item.entryId,
            index = index,
            title = item.title,
            artist = item.artist,
            addedBy = names[item.addedBy].orEmpty(),
            isCurrent = isCurrent,
            canRemove = canRemoveAny || (item.addedBy.isNotBlank() && item.addedBy == selfId)
        )
    }
}

/** What the player's loop/shuffle settings mean as one of the three room modes (null: neither). */
internal fun jamPlayMode(loop: LoopState, shuffle: Boolean): JamPlayMode? = when {
    shuffle -> JamPlayMode.Shuffle
    loop == LoopState.ONE -> JamPlayMode.LoopOne
    loop == LoopState.ALL -> JamPlayMode.PlayAll
    else -> null
}

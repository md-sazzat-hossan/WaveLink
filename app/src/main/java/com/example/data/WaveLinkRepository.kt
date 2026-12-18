package com.example.data

import android.content.Context
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import com.example.audio.ActivePttSpeaker
import com.example.audio.AudioEngine
import com.example.audio.WaveLinkAudioService
import com.example.data.local.ChatMessageEntity
import com.example.data.local.DeliveryStatus
import com.example.data.local.PeerProfileEntity
import com.example.data.local.WaveLinkDao
import com.example.data.prefs.UserPreferences
import com.example.data.prefs.UserProfile
import com.example.network.DiscoveredPeer
import com.example.network.LocalNetworkInfo
import com.example.network.NetworkEvent
import com.example.network.P2pNetworkManager
import com.example.network.WaveLinkProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface CallSessionState {
    data object Idle : CallSessionState
    data class OutgoingRinging(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val peerIp: String
    ) : CallSessionState

    data class IncomingRinging(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val peerIp: String
    ) : CallSessionState

    data class Connected(
        val callId: String,
        val peerId: String,
        val peerName: String,
        val peerIp: String,
        val startedAtMs: Long,
        val isMuted: Boolean = false,
        val isSpeakerOn: Boolean = false
    ) : CallSessionState

    data class Ended(val peerName: String, val reason: String) : CallSessionState
}

class WaveLinkRepository(
    private val context: Context,
    private val dao: WaveLinkDao,
    private val prefs: UserPreferences,
    val networkManager: P2pNetworkManager,
    val audioEngine: AudioEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val userProfile: Flow<UserProfile> = prefs.profileFlow
    val networkInfo: StateFlow<LocalNetworkInfo> = networkManager.networkInfo
    val onlinePeers: StateFlow<List<DiscoveredPeer>> = networkManager.peers
    val savedPeers: Flow<List<PeerProfileEntity>> = dao.observePeers()
    val allMessages: Flow<List<ChatMessageEntity>> = dao.observeAllMessagesDesc()
    val typingPeerIds: StateFlow<Set<String>> = networkManager.typingPeerIds

    val txAmplitude: StateFlow<Float> = audioEngine.txAmplitude
    val rxAmplitude: StateFlow<Float> = audioEngine.rxAmplitude
    val isPttTransmitting: StateFlow<Boolean> = audioEngine.isPttTransmitting
    val incomingPttSpeaker: StateFlow<ActivePttSpeaker?> = audioEngine.incomingPttSpeaker

    private val _callState = MutableStateFlow<CallSessionState>(CallSessionState.Idle)
    val callState: StateFlow<CallSessionState> = _callState.asStateFlow()

    @Volatile
    private var activeConversationId: String? = null

    @Volatile
    private var started = false

    private var ringtone: Ringtone? = null
    private var ringbackJob: Job? = null
    private var callTimeoutJob: Job? = null
    private var endBannerJob: Job? = null

    fun startEngine() {
        if (started) return
        started = true
        scope.launch {
            val profile = prefs.ensureInitialized()
            audioEngine.setIdentity(profile.deviceId)
            audioEngine.setRogerBeepEnabled(profile.rogerBeepEnabled)
            networkManager.start(profile.deviceId, profile.displayName, profile.avatarHue)
            audioEngine.startPttReceiver()

            launch { observeProfileUpdates() }
            launch { observeDiscoveredPeers() }
            launch { observeNetworkEvents() }
        }
    }

    private suspend fun observeProfileUpdates() {
        prefs.profileFlow.collect { profile ->
            audioEngine.setRogerBeepEnabled(profile.rogerBeepEnabled)
            networkManager.updateIdentity(profile.displayName, profile.avatarHue)
        }
    }

    private suspend fun observeDiscoveredPeers() {
        networkManager.peers.collect { peers ->
            for (peer in peers) {
                val existing = dao.getPeerById(peer.id)
                dao.upsertPeer(
                    PeerProfileEntity(
                        peerId = peer.id,
                        name = peer.name,
                        lastIp = peer.ipAddress,
                        avatarHue = peer.avatarHue,
                        lastSeenMs = peer.lastSeenMs,
                        unreadCount = existing?.unreadCount ?: 0
                    )
                )
            }
        }
    }

    private suspend fun observeNetworkEvents() {
        networkManager.events.collect { event ->
            when (event) {
                is NetworkEvent.ChatMessageReceived -> {
                    val convId = if (event.channel == WaveLinkProtocol.CHANNEL_ZONE) {
                        WaveLinkProtocol.CHANNEL_ZONE
                    } else {
                        event.senderId
                    }
                    val existingPeer = dao.getPeerById(event.senderId)
                    val shouldIncrementUnread = convId != activeConversationId &&
                        convId != WaveLinkProtocol.CHANNEL_ZONE
                    dao.upsertPeer(
                        PeerProfileEntity(
                            peerId = event.senderId,
                            name = event.senderName,
                            lastIp = event.senderIp,
                            avatarHue = existingPeer?.avatarHue ?: 165,
                            lastSeenMs = System.currentTimeMillis(),
                            unreadCount = (existingPeer?.unreadCount ?: 0) + if (shouldIncrementUnread) 1 else 0
                        )
                    )
                    dao.insertMessage(
                        ChatMessageEntity(
                            msgId = event.msgId,
                            conversationId = convId,
                            senderId = event.senderId,
                            senderName = event.senderName,
                            text = event.text,
                            timestamp = event.timestamp,
                            isFromMe = false,
                            deliveryStatus = DeliveryStatus.DELIVERED
                        )
                    )
                }

                is NetworkEvent.ChatAckReceived -> {
                    dao.updateDeliveryStatus(event.msgId, DeliveryStatus.DELIVERED)
                }

                is NetworkEvent.CallInviteReceived -> {
                    if (_callState.value !is CallSessionState.Idle) {
                        // Busy -> politely reject
                        networkManager.sendCallSignal(
                            peerIp = event.callerIp,
                            peerTcpPort = WaveLinkProtocol.CHAT_CALL_TCP_PORT,
                            signalType = "CALL_REJECT",
                            callId = event.callId
                        )
                    } else {
                        _callState.value = CallSessionState.IncomingRinging(
                            callId = event.callId,
                            peerId = event.callerId,
                            peerName = event.callerName,
                            peerIp = event.callerIp
                        )
                        startIncomingRingtone()
                        startCallRingingTimeout(event.callId, event.callerName)
                    }
                }

                is NetworkEvent.CallAcceptReceived -> {
                    val current = _callState.value
                    if (current is CallSessionState.OutgoingRinging && current.callId == event.callId) {
                        stopRingingEffects()
                        val speaker = prefs.profileFlow.first().defaultSpeakerCall
                        _callState.value = CallSessionState.Connected(
                            callId = current.callId,
                            peerId = current.peerId,
                            peerName = current.peerName,
                            peerIp = current.peerIp,
                            startedAtMs = System.currentTimeMillis(),
                            isMuted = false,
                            isSpeakerOn = speaker
                        )
                        audioEngine.startFullDuplexCall(current.peerIp, speaker)
                        try {
                            WaveLinkAudioService.start(
                                context,
                                "Call with ${current.peerName}",
                                "Offline Wi-Fi voice • 0 MB data"
                            )
                        } catch (_: Exception) {
                        }
                    }
                }

                is NetworkEvent.CallRejectReceived -> {
                    val current = _callState.value
                    if (current is CallSessionState.OutgoingRinging && current.callId == event.callId) {
                        finishCallUi(current.peerName, event.reason.ifBlank { "Call declined" })
                    }
                }

                is NetworkEvent.CallEndReceived -> {
                    val current = _callState.value
                    val matchId = when (current) {
                        is CallSessionState.Connected -> current.callId to current.peerName
                        is CallSessionState.IncomingRinging -> current.callId to current.peerName
                        is CallSessionState.OutgoingRinging -> current.callId to current.peerName
                        else -> null
                    }
                    if (matchId != null && matchId.first == event.callId) {
                        finishCallUi(matchId.second, "Call ended")
                    }
                }
            }
        }
    }

    fun observeMessages(conversationId: String): Flow<List<ChatMessageEntity>> {
        return dao.observeMessages(conversationId)
    }

    suspend fun setActiveConversation(conversationId: String?) {
        activeConversationId = conversationId
        if (conversationId != null && conversationId != WaveLinkProtocol.CHANNEL_ZONE) {
            dao.clearUnread(conversationId)
        }
    }

    suspend fun sendMessage(conversationId: String, rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        val profile = prefs.profileFlow.first()
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val isZone = conversationId == WaveLinkProtocol.CHANNEL_ZONE
        val channel = if (isZone) WaveLinkProtocol.CHANNEL_ZONE else WaveLinkProtocol.CHANNEL_DIRECT

        val entity = ChatMessageEntity(
            msgId = msgId,
            conversationId = conversationId,
            senderId = profile.deviceId,
            senderName = profile.displayName,
            text = text,
            timestamp = now,
            isFromMe = true,
            deliveryStatus = DeliveryStatus.SENDING
        )
        dao.insertMessage(entity)

        val peer = if (isZone) null else {
            networkManager.getPeerById(conversationId) ?: dao.getPeerById(conversationId)?.let {
                DiscoveredPeer(id = it.peerId, name = it.name, ipAddress = it.lastIp)
            }
        }

        val sent = networkManager.sendChatMessage(
            peer = peer,
            msgId = msgId,
            channel = channel,
            text = text,
            timestamp = now
        )
        dao.updateDeliveryStatus(
            msgId = msgId,
            status = if (sent) DeliveryStatus.SENT else DeliveryStatus.SENDING
        )
    }

    suspend fun notifyTyping(conversationId: String, isTyping: Boolean) {
        if (conversationId == WaveLinkProtocol.CHANNEL_ZONE) return
        val peer = networkManager.getPeerById(conversationId) ?: return
        networkManager.sendTypingIndicator(peer, isTyping)
    }

    suspend fun clearConversation(conversationId: String) {
        dao.clearConversation(conversationId)
    }

    fun startWalkieTalk(targetPeerId: String?) {
        audioEngine.startPttTransmit {
            networkManager.getBroadcastAndPeerPttTargets(targetPeerId)
        }
    }

    fun stopWalkieTalk() {
        audioEngine.stopPttTransmit()
    }

    fun initiateCall(peer: DiscoveredPeer) {
        if (_callState.value !is CallSessionState.Idle) return
        val callId = UUID.randomUUID().toString()
        _callState.value = CallSessionState.OutgoingRinging(
            callId = callId,
            peerId = peer.id,
            peerName = peer.name,
            peerIp = peer.ipAddress
        )
        startOutgoingRingback()
        startCallRingingTimeout(callId, peer.name)

        scope.launch {
            val sent = networkManager.sendCallSignal(
                peerIp = peer.ipAddress,
                peerTcpPort = peer.tcpPort,
                signalType = "CALL_INVITE",
                callId = callId
            )
            if (!sent) {
                finishCallUi(peer.name, "Device unreachable on local Wi-Fi")
            }
        }
    }

    fun acceptIncomingCall() {
        val current = _callState.value as? CallSessionState.IncomingRinging ?: return
        stopRingingEffects()
        scope.launch {
            val speaker = prefs.profileFlow.first().defaultSpeakerCall
            val ok = networkManager.sendCallSignal(
                peerIp = current.peerIp,
                peerTcpPort = WaveLinkProtocol.CHAT_CALL_TCP_PORT,
                signalType = "CALL_ACCEPT",
                callId = current.callId
            )
            if (ok) {
                _callState.value = CallSessionState.Connected(
                    callId = current.callId,
                    peerId = current.peerId,
                    peerName = current.peerName,
                    peerIp = current.peerIp,
                    startedAtMs = System.currentTimeMillis(),
                    isMuted = false,
                    isSpeakerOn = speaker
                )
                audioEngine.startFullDuplexCall(current.peerIp, speaker)
                try {
                    WaveLinkAudioService.start(
                        context,
                        "Call with ${current.peerName}",
                        "Offline Wi-Fi voice • 0 MB data"
                    )
                } catch (_: Exception) {
                }
            } else {
                finishCallUi(current.peerName, "Connection lost")
            }
        }
    }

    fun rejectIncomingCall() {
        val current = _callState.value as? CallSessionState.IncomingRinging ?: return
        stopRingingEffects()
        scope.launch {
            networkManager.sendCallSignal(
                peerIp = current.peerIp,
                peerTcpPort = WaveLinkProtocol.CHAT_CALL_TCP_PORT,
                signalType = "CALL_REJECT",
                callId = current.callId
            )
        }
        _callState.value = CallSessionState.Idle
    }

    fun endActiveCall() {
        val current = _callState.value
        val target = when (current) {
            is CallSessionState.Connected -> Triple(current.callId, current.peerIp, current.peerName)
            is CallSessionState.OutgoingRinging -> Triple(current.callId, current.peerIp, current.peerName)
            is CallSessionState.IncomingRinging -> Triple(current.callId, current.peerIp, current.peerName)
            else -> null
        } ?: return

        scope.launch {
            networkManager.sendCallSignal(
                peerIp = target.second,
                peerTcpPort = WaveLinkProtocol.CHAT_CALL_TCP_PORT,
                signalType = "CALL_END",
                callId = target.first
            )
        }
        finishCallUi(target.third, "Call ended")
    }

    fun toggleCallMute() {
        val current = _callState.value as? CallSessionState.Connected ?: return
        val next = !current.isMuted
        audioEngine.setMuted(next)
        _callState.value = current.copy(isMuted = next)
    }

    fun toggleCallSpeaker() {
        val current = _callState.value as? CallSessionState.Connected ?: return
        val next = !current.isSpeakerOn
        audioEngine.setSpeakerphone(next)
        _callState.value = current.copy(isSpeakerOn = next)
    }

    suspend fun connectManualIp(ip: String): Result<Unit> = networkManager.connectManualIp(ip)

    fun refreshRadar() = networkManager.refreshNow()

    suspend fun updateDisplayName(name: String) = prefs.updateDisplayName(name)

    suspend fun updateRogerBeep(enabled: Boolean) = prefs.updateRogerBeep(enabled)

    suspend fun updateDefaultSpeakerCall(enabled: Boolean) = prefs.updateDefaultSpeakerCall(enabled)

    private fun finishCallUi(peerName: String, reason: String) {
        stopRingingEffects()
        audioEngine.stopFullDuplexCall()
        try {
            WaveLinkAudioService.stop(context)
        } catch (_: Exception) {
        }
        _callState.value = CallSessionState.Ended(peerName, reason)
        endBannerJob?.cancel()
        endBannerJob = scope.launch {
            delay(2200L)
            if (_callState.value is CallSessionState.Ended) {
                _callState.value = CallSessionState.Idle
            }
        }
    }

    private fun startIncomingRingtone() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply { play() }
        } catch (_: Exception) {
        }
    }

    private fun startOutgoingRingback() {
        ringbackJob?.cancel()
        ringbackJob = scope.launch {
            var gen: ToneGenerator? = null
            try {
                gen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 55)
                while (_callState.value is CallSessionState.OutgoingRinging) {
                    gen.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1000)
                    delay(3000L)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    gen?.stopTone()
                    gen?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun startCallRingingTimeout(callId: String, peerName: String) {
        callTimeoutJob?.cancel()
        callTimeoutJob = scope.launch {
            delay(30_000L)
            val current = _callState.value
            val timedOut = (current is CallSessionState.OutgoingRinging && current.callId == callId) ||
                (current is CallSessionState.IncomingRinging && current.callId == callId)
            if (timedOut) {
                finishCallUi(peerName, "No answer")
            }
        }
    }

    private fun stopRingingEffects() {
        callTimeoutJob?.cancel()
        ringbackJob?.cancel()
        try {
            ringtone?.stop()
        } catch (_: Exception) {
        }
        ringtone = null
    }
}

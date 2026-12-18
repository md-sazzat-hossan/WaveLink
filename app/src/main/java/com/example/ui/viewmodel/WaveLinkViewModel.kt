package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.audio.ActivePttSpeaker
import com.example.data.CallSessionState
import com.example.data.WaveLinkRepository
import com.example.data.local.ChatMessageEntity
import com.example.data.local.PeerProfileEntity
import com.example.data.prefs.UserProfile
import com.example.network.DiscoveredPeer
import com.example.network.LocalNetworkInfo
import com.example.network.WaveLinkProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ConversationSummary(
    val conversationId: String,
    val title: String,
    val subtitle: String,
    val ipAddress: String?,
    val isOnline: Boolean,
    val isZoneGroup: Boolean,
    val avatarHue: Int,
    val lastMessage: String,
    val lastTimestamp: Long,
    val unreadCount: Int
)

data class WaveLinkUiState(
    val userProfile: UserProfile? = null,
    val networkInfo: LocalNetworkInfo = LocalNetworkInfo(),
    val onlinePeers: List<DiscoveredPeer> = emptyList(),
    val conversations: List<ConversationSummary> = emptyList(),
    val totalUnread: Int = 0,
    val typingPeerIds: Set<String> = emptySet(),
    val callState: CallSessionState = CallSessionState.Idle,
    val isPttTransmitting: Boolean = false,
    val incomingPttSpeaker: ActivePttSpeaker? = null,
    val incomingPttSpeakerName: String? = null,
    val selectedWalkieTargetId: String? = null, // null = CH 01 All Zone
    val txAmplitude: Float = 0f,
    val rxAmplitude: Float = 0f,
    val manualConnectMessage: String? = null
)

class WaveLinkViewModel(private val repository: WaveLinkRepository) : ViewModel() {

    private val selectedWalkieTargetId = MutableStateFlow<String?>(null)
    private val manualConnectMessage = MutableStateFlow<String?>(null)

    init {
        repository.startEngine()
    }

    private val baseDataFlow = combine(
        repository.userProfile,
        repository.networkInfo,
        repository.onlinePeers,
        repository.savedPeers,
        repository.allMessages
    ) { profile, netInfo, online, saved, messages ->
        BaseSnapshot(profile, netInfo, online, saved, messages)
    }

    private val liveStateFlow = combine(
        repository.typingPeerIds,
        repository.callState,
        repository.isPttTransmitting,
        repository.incomingPttSpeaker,
        selectedWalkieTargetId
    ) { typingIds, callState, pttTx, pttRx, walkieTarget ->
        LiveSnapshot(typingIds, callState, pttTx, pttRx, walkieTarget)
    }

    private val audioLevelsFlow = combine(
        repository.txAmplitude,
        repository.rxAmplitude,
        manualConnectMessage
    ) { tx, rx, msg ->
        Triple(tx, rx, msg)
    }

    val uiState: StateFlow<WaveLinkUiState> = combine(
        baseDataFlow,
        liveStateFlow,
        audioLevelsFlow
    ) { base, live, audio ->
        val onlineMap = base.online.associateBy { it.id }
        val summaries = buildConversationSummaries(base.saved, base.online, base.messages)
        val totalUnread = summaries.sumOf { it.unreadCount }

        val speakerName = live.pttRx?.let { speaker ->
            base.online.firstOrNull { it.id.startsWith(speaker.shortSenderId) }?.name
                ?: base.saved.firstOrNull { it.peerId.startsWith(speaker.shortSenderId) }?.name
                ?: speaker.senderIp
        }

        // If selected walkie peer went offline, keep target or fallback cleanly
        WaveLinkUiState(
            userProfile = base.profile,
            networkInfo = base.netInfo,
            onlinePeers = base.online,
            conversations = summaries,
            totalUnread = totalUnread,
            typingPeerIds = live.typingIds,
            callState = live.callState,
            isPttTransmitting = live.pttTx,
            incomingPttSpeaker = live.pttRx,
            incomingPttSpeakerName = speakerName,
            selectedWalkieTargetId = live.walkieTarget,
            txAmplitude = audio.first,
            rxAmplitude = audio.second,
            manualConnectMessage = audio.third
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = WaveLinkUiState()
    )

    fun observeConversation(conversationId: String): Flow<List<ChatMessageEntity>> {
        return repository.observeMessages(conversationId)
    }

    fun setActiveConversation(conversationId: String?) {
        viewModelScope.launch {
            repository.setActiveConversation(conversationId)
        }
    }

    fun sendMessage(conversationId: String, text: String) {
        viewModelScope.launch {
            repository.sendMessage(conversationId, text)
        }
    }

    fun notifyTyping(conversationId: String, isTyping: Boolean) {
        viewModelScope.launch {
            repository.notifyTyping(conversationId, isTyping)
        }
    }

    fun clearConversation(conversationId: String) {
        viewModelScope.launch {
            repository.clearConversation(conversationId)
        }
    }

    fun selectWalkieTarget(peerId: String?) {
        selectedWalkieTargetId.value = peerId
    }

    fun startWalkieTalk() {
        repository.startWalkieTalk(selectedWalkieTargetId.value)
    }

    fun stopWalkieTalk() {
        repository.stopWalkieTalk()
    }

    fun initiateCall(peer: DiscoveredPeer) {
        repository.initiateCall(peer)
    }

    fun initiateCallById(peerId: String) {
        val peer = uiState.value.onlinePeers.firstOrNull { it.id == peerId } ?: return
        repository.initiateCall(peer)
    }

    fun acceptIncomingCall() = repository.acceptIncomingCall()

    fun rejectIncomingCall() = repository.rejectIncomingCall()

    fun endActiveCall() = repository.endActiveCall()

    fun toggleCallMute() = repository.toggleCallMute()

    fun toggleCallSpeaker() = repository.toggleCallSpeaker()

    fun connectManualIp(ip: String) {
        viewModelScope.launch {
            val result = repository.connectManualIp(ip)
            manualConnectMessage.value = result.fold(
                onSuccess = { "Connected ping sent to $ip" },
                onFailure = { it.message ?: "Could not reach $ip" }
            )
        }
    }

    fun clearManualMessage() {
        manualConnectMessage.value = null
    }

    fun refreshRadar() = repository.refreshRadar()

    fun updateDisplayName(name: String) {
        viewModelScope.launch {
            repository.updateDisplayName(name)
        }
    }

    fun updateRogerBeep(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateRogerBeep(enabled)
        }
    }

    fun updateDefaultSpeakerCall(enabled: Boolean) {
        viewModelScope.launch {
            repository.updateDefaultSpeakerCall(enabled)
        }
    }

    private fun buildConversationSummaries(
        saved: List<PeerProfileEntity>,
        online: List<DiscoveredPeer>,
        messages: List<ChatMessageEntity>
    ): List<ConversationSummary> {
        val onlineMap = online.associateBy { it.id }
        val latestByConv = messages.groupBy { it.conversationId }.mapValues { it.value.firstOrNull() }

        val zoneLatest = latestByConv[WaveLinkProtocol.CHANNEL_ZONE]
        val zoneSummary = ConversationSummary(
            conversationId = WaveLinkProtocol.CHANNEL_ZONE,
            title = "Zone Broadcast",
            subtitle = "${online.size} online on this Wi-Fi/Hotspot",
            ipAddress = null,
            isOnline = online.isNotEmpty(),
            isZoneGroup = true,
            avatarHue = 165,
            lastMessage = zoneLatest?.let {
                if (it.isFromMe) "You: ${it.text}" else "${it.senderName}: ${it.text}"
            } ?: "Message everyone on the same Wi-Fi or Hotspot",
            lastTimestamp = zoneLatest?.timestamp ?: 0L,
            unreadCount = 0
        )

        val savedMap = saved.associateBy { it.peerId }
        val allPeerIds = (online.map { it.id } + saved.map { it.peerId }).distinct()

        val peerSummaries = allPeerIds.map { peerId ->
            val on = onlineMap[peerId]
            val sv = savedMap[peerId]
            val latest = latestByConv[peerId]
            val name = on?.name ?: sv?.name ?: "Peer"
            val ip = on?.ipAddress ?: sv?.lastIp
            ConversationSummary(
                conversationId = peerId,
                title = name,
                subtitle = if (on != null) "Online • $ip" else "Offline • Last IP $ip",
                ipAddress = ip,
                isOnline = on != null,
                isZoneGroup = false,
                avatarHue = on?.avatarHue ?: sv?.avatarHue ?: 190,
                lastMessage = latest?.let {
                    if (it.isFromMe) "You: ${it.text}" else it.text
                } ?: "Tap to start offline chat",
                lastTimestamp = latest?.timestamp ?: sv?.lastSeenMs ?: 0L,
                unreadCount = sv?.unreadCount ?: 0
            )
        }.sortedWith(
            compareByDescending<ConversationSummary> { it.isOnline }
                .thenByDescending { it.lastTimestamp }
        )

        return listOf(zoneSummary) + peerSummaries
    }

    private data class BaseSnapshot(
        val profile: UserProfile,
        val netInfo: LocalNetworkInfo,
        val online: List<DiscoveredPeer>,
        val saved: List<PeerProfileEntity>,
        val messages: List<ChatMessageEntity>
    )

    private data class LiveSnapshot(
        val typingIds: Set<String>,
        val callState: CallSessionState,
        val pttTx: Boolean,
        val pttRx: ActivePttSpeaker?,
        val walkieTarget: String?
    )

    class Factory(private val repository: WaveLinkRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return WaveLinkViewModel(repository) as T
        }
    }
}

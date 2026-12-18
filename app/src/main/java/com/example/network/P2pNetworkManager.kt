package com.example.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class DiscoveredPeer(
    val id: String,
    val name: String,
    val ipAddress: String,
    val tcpPort: Int = WaveLinkProtocol.CHAT_CALL_TCP_PORT,
    val pttPort: Int = WaveLinkProtocol.PTT_UDP_PORT,
    val callPort: Int = WaveLinkProtocol.CALL_AUDIO_UDP_PORT,
    val avatarHue: Int = 165,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isManual: Boolean = false
)

sealed interface NetworkEvent {
    data class ChatMessageReceived(
        val msgId: String,
        val senderId: String,
        val senderName: String,
        val senderIp: String,
        val channel: String,
        val text: String,
        val timestamp: Long
    ) : NetworkEvent

    data class ChatAckReceived(
        val msgId: String,
        val senderId: String
    ) : NetworkEvent

    data class CallInviteReceived(
        val callId: String,
        val callerId: String,
        val callerName: String,
        val callerIp: String
    ) : NetworkEvent

    data class CallAcceptReceived(
        val callId: String,
        val peerId: String,
        val peerIp: String
    ) : NetworkEvent

    data class CallRejectReceived(
        val callId: String,
        val peerId: String,
        val reason: String
    ) : NetworkEvent

    data class CallEndReceived(
        val callId: String,
        val peerId: String
    ) : NetworkEvent
}

class P2pNetworkManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _networkInfo = MutableStateFlow(LocalNetworkInfo())
    val networkInfo: StateFlow<LocalNetworkInfo> = _networkInfo.asStateFlow()

    private val _peers = MutableStateFlow<List<DiscoveredPeer>>(emptyList())
    val peers: StateFlow<List<DiscoveredPeer>> = _peers.asStateFlow()

    private val _typingPeerIds = MutableStateFlow<Set<String>>(emptySet())
    val typingPeerIds: StateFlow<Set<String>> = _typingPeerIds.asStateFlow()

    private val _events = MutableSharedFlow<NetworkEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<NetworkEvent> = _events.asSharedFlow()

    private val peerMap = ConcurrentHashMap<String, DiscoveredPeer>()
    private val manualIps = ConcurrentHashMap.newKeySet<String>()
    private val typingExpiryJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var localDeviceId: String = ""

    @Volatile
    private var localDeviceName: String = "WaveLink User"

    @Volatile
    private var localAvatarHue: Int = 165

    @Volatile
    private var isRunning = false

    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastSocket: MulticastSocket? = null
    private var tcpServerSocket: ServerSocket? = null

    private var nsdManager: NsdManager? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null

    private val workerJobs = mutableListOf<Job>()

    fun start(deviceId: String, deviceName: String, avatarHue: Int) {
        localDeviceId = deviceId
        localDeviceName = deviceName
        localAvatarHue = avatarHue
        if (isRunning) return
        isRunning = true

        acquireMulticastLock()
        refreshNetworkInfo()

        workerJobs += scope.launch { runNetworkMonitorLoop() }
        workerJobs += scope.launch { runUdpBroadcastSenderLoop() }
        workerJobs += scope.launch { runUdpDiscoveryListenerLoop() }
        workerJobs += scope.launch { runMulticastDiscoveryListenerLoop() }
        workerJobs += scope.launch { runTcpServerLoop() }

        startNsd()
    }

    fun updateIdentity(deviceName: String, avatarHue: Int) {
        localDeviceName = deviceName
        localAvatarHue = avatarHue
        scope.launch {
            sendDiscoveryBeaconBurst()
        }
    }

    fun refreshNow() {
        scope.launch {
            refreshNetworkInfo()
            sendDiscoveryBeaconBurst()
        }
    }

    fun stop() {
        isRunning = false
        workerJobs.forEach { it.cancel() }
        workerJobs.clear()
        stopNsd()
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        try {
            multicastSocket?.close()
        } catch (_: Exception) {
        }
        try {
            tcpServerSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null
        multicastSocket = null
        tcpServerSocket = null
        releaseMulticastLock()
    }

    suspend fun connectManualIp(ip: String): Result<Unit> {
        val cleanIp = ip.trim()
        if (!isValidIpv4(cleanIp)) {
            return Result.failure(IllegalArgumentException("Enter a valid IPv4 address (e.g. 192.168.43.1)"))
        }
        if (cleanIp == _networkInfo.value.localIp) {
            return Result.failure(IllegalArgumentException("That is this device's own IP address"))
        }
        manualIps.add(cleanIp)
        return try {
            val targetAddr = InetAddress.getByName(cleanIp)
            val helloBytes = WaveLinkProtocol.buildBeaconJson(
                localDeviceId,
                localDeviceName,
                localAvatarHue
            ).toByteArray(StandardCharsets.UTF_8)

            DatagramSocket().use { sock ->
                sock.send(
                    DatagramPacket(
                        helloBytes,
                        helloBytes.size,
                        targetAddr,
                        WaveLinkProtocol.DISCOVERY_UDP_PORT
                    )
                )
            }

            val pingJson = WaveLinkProtocol.buildPingJson(
                localDeviceId,
                localDeviceName,
                localAvatarHue
            )
            sendTcpJson(cleanIp, WaveLinkProtocol.CHAT_CALL_TCP_PORT, pingJson)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendChatMessage(
        peer: DiscoveredPeer?,
        msgId: String,
        channel: String,
        text: String,
        timestamp: Long
    ): Boolean {
        val json = WaveLinkProtocol.buildChatMsgJson(
            msgId = msgId,
            senderId = localDeviceId,
            senderName = localDeviceName,
            channel = channel,
            text = text,
            timestamp = timestamp
        )
        return if (channel == WaveLinkProtocol.CHANNEL_ZONE) {
            val targets = peerMap.values.toList()
            var anySent = false
            for (target in targets) {
                if (sendTcpJson(target.ipAddress, target.tcpPort, json)) {
                    anySent = true
                }
            }
            anySent
        } else if (peer != null) {
            sendTcpJson(peer.ipAddress, peer.tcpPort, json)
        } else {
            false
        }
    }

    suspend fun sendTypingIndicator(peer: DiscoveredPeer, isTyping: Boolean) {
        val json = WaveLinkProtocol.buildTypingJson(localDeviceId, localDeviceName, isTyping)
        sendTcpJson(peer.ipAddress, peer.tcpPort, json)
    }

    suspend fun sendCallSignal(
        peerIp: String,
        peerTcpPort: Int,
        signalType: String,
        callId: String
    ): Boolean {
        val json = WaveLinkProtocol.buildCallSignalJson(
            type = signalType,
            callId = callId,
            senderId = localDeviceId,
            senderName = localDeviceName
        )
        return sendTcpJson(peerIp, peerTcpPort, json)
    }

    fun getBroadcastAndPeerPttTargets(selectedPeerId: String?): List<InetAddress> {
        val info = _networkInfo.value
        val targets = linkedSetOf<InetAddress>()
        if (selectedPeerId != null) {
            peerMap[selectedPeerId]?.let { peer ->
                try {
                    targets.add(InetAddress.getByName(peer.ipAddress))
                } catch (_: Exception) {
                }
            }
        } else {
            info.broadcastAddresses.forEach { targets.add(it) }
            peerMap.values.forEach { peer ->
                try {
                    targets.add(InetAddress.getByName(peer.ipAddress))
                } catch (_: Exception) {
                }
            }
            try {
                targets.add(InetAddress.getByName(WaveLinkProtocol.MULTICAST_GROUP))
            } catch (_: Exception) {
            }
        }
        return targets.toList()
    }

    fun getPeerById(peerId: String): DiscoveredPeer? = peerMap[peerId]

    private fun refreshNetworkInfo() {
        _networkInfo.value = NetworkTopologyHelper.inspectLocalNetwork(context)
    }

    private suspend fun runNetworkMonitorLoop() {
        while (currentCoroutineContext().isActive && isRunning) {
            refreshNetworkInfo()
            pruneStalePeers()
            delay(3000L)
        }
    }

    private suspend fun runUdpBroadcastSenderLoop() {
        while (currentCoroutineContext().isActive && isRunning) {
            sendDiscoveryBeaconBurst()
            delay(2500L)
        }
    }

    private fun sendDiscoveryBeaconBurst() {
        val info = NetworkTopologyHelper.inspectLocalNetwork(context)
        _networkInfo.value = info
        if (info.localIp == null && manualIps.isEmpty()) return

        val payload = WaveLinkProtocol.buildBeaconJson(
            localDeviceId,
            localDeviceName,
            localAvatarHue
        ).toByteArray(StandardCharsets.UTF_8)

        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                for (bcast in info.broadcastAddresses) {
                    try {
                        sock.send(
                            DatagramPacket(
                                payload,
                                payload.size,
                                bcast,
                                WaveLinkProtocol.DISCOVERY_UDP_PORT
                            )
                        )
                    } catch (_: Exception) {
                    }
                }
                try {
                    val mcast = InetAddress.getByName(WaveLinkProtocol.MULTICAST_GROUP)
                    sock.send(
                        DatagramPacket(
                            payload,
                            payload.size,
                            mcast,
                            WaveLinkProtocol.DISCOVERY_UDP_PORT
                        )
                    )
                } catch (_: Exception) {
                }
                for (manualIp in manualIps) {
                    try {
                        val addr = InetAddress.getByName(manualIp)
                        sock.send(
                            DatagramPacket(
                                payload,
                                payload.size,
                                addr,
                                WaveLinkProtocol.DISCOVERY_UDP_PORT
                            )
                        )
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun runUdpDiscoveryListenerLoop() {
        while (currentCoroutineContext().isActive && isRunning) {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(WaveLinkProtocol.DISCOVERY_UDP_PORT))
                }
                udpSocket = sock
                val buffer = ByteArray(2048)
                while (currentCoroutineContext().isActive && isRunning && !sock.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    sock.receive(packet)
                    val senderIp = packet.address?.hostAddress ?: continue
                    if (senderIp == _networkInfo.value.localIp) continue
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                    handleBeaconJson(msg, senderIp)
                }
            } catch (_: Exception) {
                delay(1500L)
            }
        }
    }

    private suspend fun runMulticastDiscoveryListenerLoop() {
        while (currentCoroutineContext().isActive && isRunning) {
            try {
                val group = InetAddress.getByName(WaveLinkProtocol.MULTICAST_GROUP)
                val sock = MulticastSocket(WaveLinkProtocol.DISCOVERY_UDP_PORT).apply {
                    reuseAddress = true
                    @Suppress("DEPRECATION")
                    joinGroup(group)
                }
                multicastSocket = sock
                val buffer = ByteArray(2048)
                while (currentCoroutineContext().isActive && isRunning && !sock.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    sock.receive(packet)
                    val senderIp = packet.address?.hostAddress ?: continue
                    if (senderIp == _networkInfo.value.localIp) continue
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                    handleBeaconJson(msg, senderIp)
                }
            } catch (_: Exception) {
                delay(2500L)
            }
        }
    }

    private fun handleBeaconJson(raw: String, senderIp: String) {
        try {
            val json = JSONObject(raw)
            if (json.optString("type") != "HELLO") return
            val id = json.optString("id")
            if (id.isBlank() || id == localDeviceId) return
            val name = json.optString("name", "Peer").ifBlank { "Peer" }
            val tcpPort = json.optInt("tcpPort", WaveLinkProtocol.CHAT_CALL_TCP_PORT)
            val pttPort = json.optInt("pttPort", WaveLinkProtocol.PTT_UDP_PORT)
            val callPort = json.optInt("callPort", WaveLinkProtocol.CALL_AUDIO_UDP_PORT)
            val hue = json.optInt("avatarHue", 165)

            upsertPeer(
                DiscoveredPeer(
                    id = id,
                    name = name,
                    ipAddress = senderIp,
                    tcpPort = tcpPort,
                    pttPort = pttPort,
                    callPort = callPort,
                    avatarHue = hue,
                    lastSeenMs = System.currentTimeMillis(),
                    isManual = manualIps.contains(senderIp)
                )
            )
        } catch (_: Exception) {
        }
    }

    private suspend fun runTcpServerLoop() {
        while (currentCoroutineContext().isActive && isRunning) {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(WaveLinkProtocol.CHAT_CALL_TCP_PORT))
                }
                tcpServerSocket = server
                while (currentCoroutineContext().isActive && isRunning && !server.isClosed) {
                    val client = server.accept()
                    scope.launch {
                        handleTcpClient(client)
                    }
                }
            } catch (_: Exception) {
                delay(1500L)
            }
        }
    }

    private suspend fun handleTcpClient(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 5000
                val remoteIp = socket.inetAddress?.hostAddress ?: return
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                val line = reader.readLine() ?: return
                val json = JSONObject(line)
                when (json.optString("type")) {
                    "PING" -> {
                        val senderId = json.optString("senderId")
                        val senderName = json.optString("senderName", "Peer")
                        val hue = json.optInt("avatarHue", 165)
                        if (senderId.isNotBlank() && senderId != localDeviceId) {
                            upsertPeer(
                                DiscoveredPeer(
                                    id = senderId,
                                    name = senderName,
                                    ipAddress = remoteIp,
                                    avatarHue = hue,
                                    lastSeenMs = System.currentTimeMillis(),
                                    isManual = true
                                )
                            )
                            manualIps.add(remoteIp)
                            // Reply back with our beacon so the initiator also learns about us
                            sendTcpJson(
                                remoteIp,
                                WaveLinkProtocol.CHAT_CALL_TCP_PORT,
                                WaveLinkProtocol.buildPingJson(localDeviceId, localDeviceName, localAvatarHue)
                            )
                        }
                    }

                    "CHAT_MSG" -> {
                        val msgId = json.optString("msgId")
                        val senderId = json.optString("senderId")
                        val senderName = json.optString("senderName", "Peer")
                        val channel = json.optString("channel", WaveLinkProtocol.CHANNEL_DIRECT)
                        val text = json.optString("text")
                        val ts = json.optLong("ts", System.currentTimeMillis())
                        if (senderId.isNotBlank() && senderId != localDeviceId) {
                            ensurePeerKnown(senderId, senderName, remoteIp)
                            _events.emit(
                                NetworkEvent.ChatMessageReceived(
                                    msgId = msgId,
                                    senderId = senderId,
                                    senderName = senderName,
                                    senderIp = remoteIp,
                                    channel = channel,
                                    text = text,
                                    timestamp = ts
                                )
                            )
                            // Send ACK back immediately
                            val ackJson = WaveLinkProtocol.buildChatAckJson(msgId, localDeviceId)
                            sendTcpJson(remoteIp, WaveLinkProtocol.CHAT_CALL_TCP_PORT, ackJson)
                        }
                    }

                    "CHAT_ACK" -> {
                        val msgId = json.optString("msgId")
                        val senderId = json.optString("senderId")
                        if (msgId.isNotBlank()) {
                            _events.emit(NetworkEvent.ChatAckReceived(msgId, senderId))
                        }
                    }

                    "TYPING" -> {
                        val senderId = json.optString("senderId")
                        val isTyping = json.optBoolean("isTyping", false)
                        if (senderId.isNotBlank() && senderId != localDeviceId) {
                            updateTypingPeer(senderId, isTyping)
                        }
                    }

                    "CALL_INVITE" -> {
                        val callId = json.optString("callId")
                        val callerId = json.optString("senderId")
                        val callerName = json.optString("senderName", "Peer")
                        if (callerId.isNotBlank() && callerId != localDeviceId) {
                            ensurePeerKnown(callerId, callerName, remoteIp)
                            _events.emit(
                                NetworkEvent.CallInviteReceived(
                                    callId = callId,
                                    callerId = callerId,
                                    callerName = callerName,
                                    callerIp = remoteIp
                                )
                            )
                        }
                    }

                    "CALL_ACCEPT" -> {
                        val callId = json.optString("callId")
                        val peerId = json.optString("senderId")
                        _events.emit(NetworkEvent.CallAcceptReceived(callId, peerId, remoteIp))
                    }

                    "CALL_REJECT" -> {
                        val callId = json.optString("callId")
                        val peerId = json.optString("senderId")
                        val reason = json.optString("reason", "Declined")
                        _events.emit(NetworkEvent.CallRejectReceived(callId, peerId, reason))
                    }

                    "CALL_END" -> {
                        val callId = json.optString("callId")
                        val peerId = json.optString("senderId")
                        _events.emit(NetworkEvent.CallEndReceived(callId, peerId))
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun updateTypingPeer(peerId: String, isTyping: Boolean) {
        typingExpiryJobs.remove(peerId)?.cancel()
        if (isTyping) {
            _typingPeerIds.value = _typingPeerIds.value + peerId
            typingExpiryJobs[peerId] = scope.launch {
                delay(4000L)
                _typingPeerIds.value = _typingPeerIds.value - peerId
            }
        } else {
            _typingPeerIds.value = _typingPeerIds.value - peerId
        }
    }

    private fun ensurePeerKnown(id: String, name: String, ip: String) {
        val existing = peerMap[id]
        upsertPeer(
            existing?.copy(
                name = name.ifBlank { existing.name },
                ipAddress = ip,
                lastSeenMs = System.currentTimeMillis()
            ) ?: DiscoveredPeer(
                id = id,
                name = name,
                ipAddress = ip,
                lastSeenMs = System.currentTimeMillis()
            )
        )
    }

    private fun upsertPeer(peer: DiscoveredPeer) {
        peerMap[peer.id] = peer
        emitPeers()
    }

    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        var removed = false
        val iterator = peerMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val age = now - entry.value.lastSeenMs
            if (!entry.value.isManual && age > 14_000L) {
                iterator.remove()
                removed = true
            }
        }
        if (removed) {
            emitPeers()
        }
    }

    private fun emitPeers() {
        _peers.value = peerMap.values.sortedBy { it.name.lowercase() }
    }

    private fun sendTcpJson(ip: String, port: Int, jsonLine: String): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), 2500)
                val writer = PrintWriter(socket.getOutputStream(), true)
                writer.println(jsonLine)
                writer.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun startNsd() {
        try {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager

            val serviceName = "WaveLink-${localDeviceId.take(6)}"
            val serviceInfo = NsdServiceInfo().apply {
                this.serviceName = serviceName
                this.serviceType = WaveLinkProtocol.NSD_SERVICE_TYPE
                this.port = WaveLinkProtocol.CHAT_CALL_TCP_PORT
            }

            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {}
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            }
            nsdRegistrationListener = regListener
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)

            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("wavelink") && service.serviceName != serviceName) {
                        resolveNsdService(manager, service)
                    }
                }

                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            nsdDiscoveryListener = discListener
            manager.discoverServices(
                WaveLinkProtocol.NSD_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                discListener
            )
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdService(manager: NsdManager, service: NsdServiceInfo) {
        try {
            manager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        serviceInfo.hostAddresses.firstOrNull { it.hostAddress?.contains('.') == true }?.hostAddress
                    } else {
                        serviceInfo.host?.hostAddress
                    }
                    if (!host.isNullOrBlank() && host != _networkInfo.value.localIp) {
                        scope.launch {
                            sendTcpJson(
                                host,
                                serviceInfo.port,
                                WaveLinkProtocol.buildPingJson(localDeviceId, localDeviceName, localAvatarHue)
                            )
                        }
                    }
                }
            })
        } catch (_: Exception) {
        }
    }

    private fun stopNsd() {
        try {
            nsdRegistrationListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Exception) {
        }
        try {
            nsdDiscoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        nsdRegistrationListener = null
        nsdDiscoveryListener = null
    }

    private fun acquireMulticastLock() {
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifiManager?.createMulticastLock("WaveLinkMulticast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        return parts.all { part ->
            val num = part.toIntOrNull() ?: return false
            num in 0..255
        }
    }
}

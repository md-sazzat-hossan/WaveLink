package com.example.network

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

object WaveLinkProtocol {
    const val NSD_SERVICE_TYPE = "_wavelink._tcp."
    const val DISCOVERY_UDP_PORT = 45454
    const val MULTICAST_GROUP = "239.255.45.45"
    const val CHAT_CALL_TCP_PORT = 45455
    const val PTT_UDP_PORT = 45456
    const val CALL_AUDIO_UDP_PORT = 45457

    const val CHANNEL_DIRECT = "DIRECT"
    const val CHANNEL_ZONE = "ZONE"

    const val AUDIO_MAGIC = "WL01"
    const val AUDIO_HEADER_SIZE = 21
    const val AUDIO_TYPE_PTT: Byte = 1
    const val AUDIO_TYPE_CALL: Byte = 2

    fun buildBeaconJson(
        deviceId: String,
        deviceName: String,
        avatarHue: Int
    ): String {
        return JSONObject().apply {
            put("type", "HELLO")
            put("id", deviceId)
            put("name", deviceName)
            put("tcpPort", CHAT_CALL_TCP_PORT)
            put("pttPort", PTT_UDP_PORT)
            put("callPort", CALL_AUDIO_UDP_PORT)
            put("avatarHue", avatarHue)
        }.toString()
    }

    fun buildChatMsgJson(
        msgId: String,
        senderId: String,
        senderName: String,
        channel: String,
        text: String,
        timestamp: Long
    ): String {
        return JSONObject().apply {
            put("type", "CHAT_MSG")
            put("msgId", msgId)
            put("senderId", senderId)
            put("senderName", senderName)
            put("channel", channel)
            put("text", text)
            put("ts", timestamp)
        }.toString()
    }

    fun buildChatAckJson(msgId: String, senderId: String): String {
        return JSONObject().apply {
            put("type", "CHAT_ACK")
            put("msgId", msgId)
            put("senderId", senderId)
        }.toString()
    }

    fun buildTypingJson(senderId: String, senderName: String, isTyping: Boolean): String {
        return JSONObject().apply {
            put("type", "TYPING")
            put("senderId", senderId)
            put("senderName", senderName)
            put("isTyping", isTyping)
        }.toString()
    }

    fun buildCallSignalJson(
        type: String,
        callId: String,
        senderId: String,
        senderName: String
    ): String {
        return JSONObject().apply {
            put("type", type)
            put("callId", callId)
            put("senderId", senderId)
            put("senderName", senderName)
        }.toString()
    }

    fun buildPingJson(senderId: String, senderName: String, avatarHue: Int): String {
        return JSONObject().apply {
            put("type", "PING")
            put("senderId", senderId)
            put("senderName", senderName)
            put("avatarHue", avatarHue)
        }.toString()
    }

    fun encodeAudioPacket(
        audioType: Byte,
        sequence: Int,
        shortSenderId: String,
        pcmBytes: ByteArray,
        pcmLength: Int
    ): ByteArray {
        val packet = ByteArray(AUDIO_HEADER_SIZE + pcmLength)
        val magicBytes = AUDIO_MAGIC.toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(magicBytes, 0, packet, 0, 4)
        packet[4] = audioType
        ByteBuffer.wrap(packet, 5, 4).putInt(sequence)
        val idBytes = shortSenderId.toByteArray(StandardCharsets.UTF_8)
        val copyLen = minOf(idBytes.size, 12)
        System.arraycopy(idBytes, 0, packet, 9, copyLen)
        System.arraycopy(pcmBytes, 0, packet, AUDIO_HEADER_SIZE, pcmLength)
        return packet
    }

    data class DecodedAudioPacket(
        val audioType: Byte,
        val sequence: Int,
        val shortSenderId: String,
        val pcmData: ByteArray,
        val pcmLength: Int
    )

    fun decodeAudioPacket(data: ByteArray, length: Int): DecodedAudioPacket? {
        if (length <= AUDIO_HEADER_SIZE) return null
        val magic = String(data, 0, 4, StandardCharsets.US_ASCII)
        if (magic != AUDIO_MAGIC) return null
        val audioType = data[4]
        val sequence = ByteBuffer.wrap(data, 5, 4).int
        val senderId = String(data, 9, 12, StandardCharsets.UTF_8).trimEnd('\u0000')
        val pcmLen = length - AUDIO_HEADER_SIZE
        val pcm = ByteArray(pcmLen)
        System.arraycopy(data, AUDIO_HEADER_SIZE, pcm, 0, pcmLen)
        return DecodedAudioPacket(
            audioType = audioType,
            sequence = sequence,
            shortSenderId = senderId,
            pcmData = pcm,
            pcmLength = pcmLen
        )
    }
}

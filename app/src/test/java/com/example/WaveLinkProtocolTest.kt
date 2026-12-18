package com.example

import com.example.network.WaveLinkProtocol
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WaveLinkProtocolTest {

    @Test
    fun `encode and decode audio packet preserves header and pcm payload`() {
        val samplePcm = ByteArray(640) { index -> (index % 127).toByte() }
        val encoded = WaveLinkProtocol.encodeAudioPacket(
            audioType = WaveLinkProtocol.AUDIO_TYPE_PTT,
            sequence = 42,
            shortSenderId = "AB12CD34EF56",
            pcmBytes = samplePcm,
            pcmLength = samplePcm.size
        )

        val decoded = WaveLinkProtocol.decodeAudioPacket(encoded, encoded.size)
        assertNotNull(decoded)
        decoded!!
        assertEquals(WaveLinkProtocol.AUDIO_TYPE_PTT, decoded.audioType)
        assertEquals(42, decoded.sequence)
        assertEquals("AB12CD34EF56", decoded.shortSenderId)
        assertEquals(640, decoded.pcmLength)
        assertArrayEquals(samplePcm, decoded.pcmData)
    }

    @Test
    fun `decode invalid magic returns null`() {
        val garbage = ByteArray(64) { 0x55 }
        assertNull(WaveLinkProtocol.decodeAudioPacket(garbage, garbage.size))
    }

    @Test
    fun `chat message json includes required fields`() {
        val jsonStr = WaveLinkProtocol.buildChatMsgJson(
            msgId = "m1",
            senderId = "peerA",
            senderName = "Sajjad",
            channel = WaveLinkProtocol.CHANNEL_DIRECT,
            text = "Kemon acho?",
            timestamp = 1700000000L
        )
        val parsed = JSONObject(jsonStr)
        assertEquals("CHAT_MSG", parsed.getString("type"))
        assertEquals("m1", parsed.getString("msgId"))
        assertEquals("peerA", parsed.getString("senderId"))
        assertEquals("Sajjad", parsed.getString("senderName"))
        assertEquals(WaveLinkProtocol.CHANNEL_DIRECT, parsed.getString("channel"))
        assertEquals("Kemon acho?", parsed.getString("text"))
        assertEquals(1700000000L, parsed.getLong("ts"))
    }
}

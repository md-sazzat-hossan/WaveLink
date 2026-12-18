package com.example.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.example.network.WaveLinkProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

data class ActivePttSpeaker(
    val shortSenderId: String,
    val senderIp: String,
    val lastPacketMs: Long
)

class AudioEngine(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val FRAME_BYTES = 640 // 20ms @ 16kHz 16-bit mono
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _txAmplitude = MutableStateFlow(0f)
    val txAmplitude: StateFlow<Float> = _txAmplitude.asStateFlow()

    private val _rxAmplitude = MutableStateFlow(0f)
    val rxAmplitude: StateFlow<Float> = _rxAmplitude.asStateFlow()

    private val _isPttTransmitting = MutableStateFlow(false)
    val isPttTransmitting: StateFlow<Boolean> = _isPttTransmitting.asStateFlow()

    private val _incomingPttSpeaker = MutableStateFlow<ActivePttSpeaker?>(null)
    val incomingPttSpeaker: StateFlow<ActivePttSpeaker?> = _incomingPttSpeaker.asStateFlow()

    private val isPttListenerRunning = AtomicBoolean(false)
    private var pttRxJob: Job? = null
    private var pttTxJob: Job? = null
    private var pttRxSocket: DatagramSocket? = null

    private val isCallRunning = AtomicBoolean(false)
    private val isMicMuted = AtomicBoolean(false)
    private var callTxJob: Job? = null
    private var callRxJob: Job? = null
    private var callRxSocket: DatagramSocket? = null

    @Volatile
    private var localShortId: String = "WL"

    @Volatile
    private var rogerBeepEnabled: Boolean = true

    fun setIdentity(deviceId: String) {
        localShortId = deviceId.take(12)
    }

    fun setRogerBeepEnabled(enabled: Boolean) {
        rogerBeepEnabled = enabled
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startPttReceiver() {
        if (isPttListenerRunning.getAndSet(true)) return
        pttRxJob = scope.launch {
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAME_BYTES * 4)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()

                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 500
                    bind(InetSocketAddress(WaveLinkProtocol.PTT_UDP_PORT))
                }
                pttRxSocket = socket

                val buffer = ByteArray(2048)
                while (isActive && isPttListenerRunning.get() && !socket.isClosed) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val decoded = WaveLinkProtocol.decodeAudioPacket(packet.data, packet.length)
                        if (decoded != null &&
                            decoded.audioType == WaveLinkProtocol.AUDIO_TYPE_PTT &&
                            decoded.shortSenderId != localShortId &&
                            !_isPttTransmitting.value
                        ) {
                            _incomingPttSpeaker.value = ActivePttSpeaker(
                                shortSenderId = decoded.shortSenderId,
                                senderIp = packet.address?.hostAddress ?: "",
                                lastPacketMs = System.currentTimeMillis()
                            )
                            _rxAmplitude.value = computeRmsNormalized(decoded.pcmData, decoded.pcmLength)
                            track.write(decoded.pcmData, 0, decoded.pcmLength)
                        }
                    } catch (_: Exception) {
                        val last = _incomingPttSpeaker.value
                        if (last != null && System.currentTimeMillis() - last.lastPacketMs > 650L) {
                            _incomingPttSpeaker.value = null
                            _rxAmplitude.value = 0f
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                _incomingPttSpeaker.value = null
                _rxAmplitude.value = 0f
                try {
                    track?.stop()
                    track?.release()
                } catch (_: Exception) {
                }
                try {
                    pttRxSocket?.close()
                } catch (_: Exception) {
                }
                pttRxSocket = null
                isPttListenerRunning.set(false)
            }
        }
    }

    fun startPttTransmit(targetsProvider: () -> List<InetAddress>) {
        if (!hasRecordAudioPermission()) return
        if (_isPttTransmitting.value) return
        _isPttTransmitting.value = true

        pttTxJob = scope.launch {
            if (rogerBeepEnabled) {
                playChirpTone(1100.0, 1480.0, 65)
            }
            var recorder: AudioRecord? = null
            var sock: DatagramSocket? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAME_BYTES * 4)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    _isPttTransmitting.value = false
                    return@launch
                }
                val ns = if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                } else null

                sock = DatagramSocket().apply { broadcast = true }
                recorder.startRecording()

                val pcm = ByteArray(FRAME_BYTES)
                var seq = 0
                while (isActive && _isPttTransmitting.value) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read > 0) {
                        _txAmplitude.value = computeRmsNormalized(pcm, read)
                        val packetBytes = WaveLinkProtocol.encodeAudioPacket(
                            audioType = WaveLinkProtocol.AUDIO_TYPE_PTT,
                            sequence = seq++,
                            shortSenderId = localShortId,
                            pcmBytes = pcm,
                            pcmLength = read
                        )
                        val targets = targetsProvider()
                        for (addr in targets) {
                            try {
                                sock.send(
                                    DatagramPacket(
                                        packetBytes,
                                        packetBytes.size,
                                        addr,
                                        WaveLinkProtocol.PTT_UDP_PORT
                                    )
                                )
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                ns?.release()
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            } finally {
                _txAmplitude.value = 0f
                try {
                    recorder?.stop()
                    recorder?.release()
                } catch (_: Exception) {
                }
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
                if (rogerBeepEnabled) {
                    playChirpTone(1480.0, 980.0, 75)
                }
            }
        }
    }

    fun stopPttTransmit() {
        _isPttTransmitting.value = false
        _txAmplitude.value = 0f
        pttTxJob?.cancel()
        pttTxJob = null
    }

    fun startFullDuplexCall(peerIp: String, speakerphoneOn: Boolean) {
        if (!hasRecordAudioPermission()) return
        stopFullDuplexCall()
        isCallRunning.set(true)
        isMicMuted.set(false)
        setSpeakerphone(speakerphoneOn)

        try {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
        } catch (_: Exception) {
        }

        // TX coroutine
        callTxJob = scope.launch {
            var recorder: AudioRecord? = null
            var sock: DatagramSocket? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAME_BYTES * 4)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return@launch

                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }

                val targetAddr = InetAddress.getByName(peerIp)
                sock = DatagramSocket()
                recorder.startRecording()

                val pcm = ByteArray(FRAME_BYTES)
                var seq = 0
                while (isActive && isCallRunning.get()) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read > 0) {
                        if (isMicMuted.get()) {
                            _txAmplitude.value = 0f
                            continue
                        }
                        _txAmplitude.value = computeRmsNormalized(pcm, read)
                        val packetBytes = WaveLinkProtocol.encodeAudioPacket(
                            audioType = WaveLinkProtocol.AUDIO_TYPE_CALL,
                            sequence = seq++,
                            shortSenderId = localShortId,
                            pcmBytes = pcm,
                            pcmLength = read
                        )
                        try {
                            sock.send(
                                DatagramPacket(
                                    packetBytes,
                                    packetBytes.size,
                                    targetAddr,
                                    WaveLinkProtocol.CALL_AUDIO_UDP_PORT
                                )
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            } finally {
                _txAmplitude.value = 0f
                try {
                    aec?.release()
                    ns?.release()
                } catch (_: Exception) {
                }
                try {
                    recorder?.stop()
                    recorder?.release()
                } catch (_: Exception) {
                }
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
            }
        }

        // RX coroutine
        callRxJob = scope.launch {
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAME_BYTES * 4)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()

                val socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    soTimeout = 500
                    bind(InetSocketAddress(WaveLinkProtocol.CALL_AUDIO_UDP_PORT))
                }
                callRxSocket = socket

                val buffer = ByteArray(2048)
                while (isActive && isCallRunning.get() && !socket.isClosed) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val decoded = WaveLinkProtocol.decodeAudioPacket(packet.data, packet.length)
                        if (decoded != null &&
                            decoded.audioType == WaveLinkProtocol.AUDIO_TYPE_CALL &&
                            decoded.shortSenderId != localShortId
                        ) {
                            _rxAmplitude.value = computeRmsNormalized(decoded.pcmData, decoded.pcmLength)
                            track.write(decoded.pcmData, 0, decoded.pcmLength)
                        }
                    } catch (_: Exception) {
                        _rxAmplitude.value = 0f
                    }
                }
            } catch (_: Exception) {
            } finally {
                _rxAmplitude.value = 0f
                try {
                    track?.stop()
                    track?.release()
                } catch (_: Exception) {
                }
                try {
                    callRxSocket?.close()
                } catch (_: Exception) {
                }
                callRxSocket = null
            }
        }
    }

    fun setMuted(muted: Boolean) {
        isMicMuted.set(muted)
        if (muted) _txAmplitude.value = 0f
    }

    @Suppress("DEPRECATION")
    fun setSpeakerphone(enabled: Boolean) {
        try {
            audioManager?.isSpeakerphoneOn = enabled
        } catch (_: Exception) {
        }
    }

    fun stopFullDuplexCall() {
        isCallRunning.set(false)
        callTxJob?.cancel()
        callRxJob?.cancel()
        callTxJob = null
        callRxJob = null
        try {
            callRxSocket?.close()
        } catch (_: Exception) {
        }
        callRxSocket = null
        _txAmplitude.value = 0f
        _rxAmplitude.value = 0f
        try {
            setSpeakerphone(false)
            audioManager?.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
    }

    fun release() {
        stopPttTransmit()
        stopFullDuplexCall()
        isPttListenerRunning.set(false)
        pttRxJob?.cancel()
        try {
            pttRxSocket?.close()
        } catch (_: Exception) {
        }
    }

    private fun computeRmsNormalized(pcm: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sum = 0.0
        val samples = length / 2
        var i = 0
        while (i + 1 < length) {
            val low = pcm[i].toInt() and 0xFF
            val high = pcm[i + 1].toInt()
            val sample = (high shl 8) or low
            val norm = sample / 32768.0
            sum += norm * norm
            i += 2
        }
        val rms = sqrt(sum / samples.coerceAtLeast(1))
        return abs(rms.toFloat() * 3.5f).coerceIn(0f, 1f)
    }

    private suspend fun playChirpTone(freqStart: Double, freqEnd: Double, durationMs: Int) {
        try {
            val totalSamples = (SAMPLE_RATE * durationMs) / 1000
            val pcm = ShortArray(totalSamples)
            for (i in 0 until totalSamples) {
                val frac = i.toDouble() / totalSamples
                val freq = freqStart + (freqEnd - freqStart) * frac
                val env = sin(PI * frac)
                pcm[i] = (sin(2.0 * PI * freq * i / SAMPLE_RATE) * 7000.0 * env).toInt().toShort()
            }
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            delay(durationMs.toLong() + 20L)
            track.stop()
            track.release()
        } catch (_: Exception) {
        }
    }
}

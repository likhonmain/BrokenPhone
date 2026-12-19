package com.likhon.brokenphone.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import com.likhon.brokenphone.protocol.BmicPacket
import com.likhon.brokenphone.protocol.ProtocolConstants
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder
import io.github.jaredmdobson.concentus.OpusSignal
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.sqrt

/**
 * Low-latency 48 kHz mono microphone capture + Opus (Concentus) or PCM16 encoder.
 * Designed around instant (<10ms) synchronized hardware release so competing Android apps
 * (Messenger, WhatsApp, Dialer, Voice Recorder) immediately obtain an unlocked HAL.
 */
class MicCaptureEngine(
    private val onEncodedPacket: (BmicPacket, Float, Long) -> Unit,
    private val onCaptureError: (String) -> Unit
) {
    private val hwLock = ReentrantLock()
    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val seqCounter = AtomicInteger(0)

    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var captureThread: Thread? = null

    @Volatile var codec: String = "OPUS"
    @Volatile var useHardwareNs: Boolean = false
    @Volatile var lastEncodeUs: Long = 0L
        private set

    val isCapturing: Boolean get() = running.get()

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        hwLock.withLock {
            if (running.get()) return true

            val minBuf = AudioRecord.getMinBufferSize(
                ProtocolConstants.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                onCaptureError("AudioRecord unsupported format (minBuf=$minBuf)")
                return false
            }

            // Keep buffer small (2-3 frames) for minimal capture latency
            val bufBytes = maxOf(minBuf, ProtocolConstants.FRAME_SAMPLES * 2 * 3)
            val format = AudioFormat.Builder()
                .setSampleRate(ProtocolConstants.SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            val recorder = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufBytes)
                    .build()
            } catch (t: Throwable) {
                onCaptureError("Failed creating AudioRecord: ${t.message}")
                return false
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                try { recorder.release() } catch (_: Throwable) {}
                onCaptureError("AudioRecord failed to initialize (microphone busy or blocked)")
                return false
            }

            try {
                if (useHardwareNs && NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                if (useHardwareNs && AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
            } catch (_: Throwable) {}

            try {
                recorder.startRecording()
            } catch (t: Throwable) {
                releaseHardwareLocked(recorder)
                onCaptureError("AudioRecord.startRecording failed: ${t.message}")
                return false
            }

            audioRecord = recorder
            running.set(true)

            captureThread = Thread({ captureLoop(recorder) }, "BrokenPhone-Capture").apply {
                isDaemon = true
                start()
            }
            return true
        }
    }

    /**
     * Synchronously stops and releases AudioRecord immediately (typically < 8 ms).
     * Called directly on YIELD from system_server before another Android app touches the HAL.
     */
    fun stopAndReleaseSync(): Long {
        val t0 = SystemClock.elapsedRealtimeNanos()
        running.set(false)
        hwLock.withLock {
            val rec = audioRecord
            audioRecord = null
            if (rec != null) {
                releaseHardwareLocked(rec)
            }
        }
        try {
            captureThread?.join(25)
        } catch (_: Throwable) {}
        captureThread = null
        return (SystemClock.elapsedRealtimeNanos() - t0) / 1000L // microseconds
    }

    private fun releaseHardwareLocked(rec: AudioRecord) {
        try { noiseSuppressor?.release() } catch (_: Throwable) {}
        try { echoCanceler?.release() } catch (_: Throwable) {}
        noiseSuppressor = null
        echoCanceler = null
        try {
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        } catch (_: Throwable) {}
        try { rec.release() } catch (_: Throwable) {}
    }

    private fun captureLoop(rec: AudioRecord) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {}

        val frameSamples = ProtocolConstants.FRAME_SAMPLES // 960 = 20ms @ 48kHz
        val pcm = ShortArray(frameSamples)
        val opusOut = ByteArray(1276)
        val pcmBytes = ByteArray(frameSamples * 2)

        val encoder = try {
            OpusEncoder(ProtocolConstants.SAMPLE_RATE, ProtocolConstants.CHANNELS, OpusApplication.OPUS_APPLICATION_VOIP).apply {
                bitrate = 48000
                signalType = OpusSignal.OPUS_SIGNAL_VOICE
                complexity = 3
                useInbandFEC = true
                packetLossPercent = 5
            }
        } catch (t: Throwable) {
            onCaptureError("OpusEncoder init failed: ${t.message}")
            null
        }

        while (running.get()) {
            var filled = 0
            while (filled < frameSamples && running.get()) {
                val n = try {
                    rec.read(pcm, filled, frameSamples - filled, AudioRecord.READ_BLOCKING)
                } catch (_: Throwable) {
                    -1
                }
                if (n <= 0) {
                    if (running.get()) {
                        SystemClock.sleep(5)
                    }
                    break
                }
                filled += n
            }

            if (!running.get() || filled < frameSamples) break

            val isMuted = muted.get()
            var rms = 0f
            if (isMuted) {
                pcm.fill(0)
            } else {
                var sumSq = 0.0
                for (i in 0 until frameSamples) {
                    val v = pcm[i] / 32768.0
                    sumSq += v * v
                }
                rms = sqrt(sumSq / frameSamples).toFloat()
            }

            val seq = seqCounter.getAndIncrement() and 0xFFFF
            val tsMs = SystemClock.elapsedRealtime()
            val tEnc0 = SystemClock.elapsedRealtimeNanos()

            val pkt: BmicPacket = if (codec.equals("PCM16", ignoreCase = true) || encoder == null) {
                val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until frameSamples) bb.putShort(pcm[i])
                val flags = if (isMuted) ProtocolConstants.FLAG_MUTED else ProtocolConstants.FLAG_NONE
                BmicPacket(ProtocolConstants.TYPE_AUDIO_PCM, flags, seq, tsMs, pcmBytes.copyOf())
            } else {
                val encodedLen = try {
                    encoder.encode(pcm, 0, frameSamples, opusOut, 0, opusOut.size)
                } catch (_: Throwable) {
                    0
                }
                if (encodedLen <= 0) continue
                val flags = ProtocolConstants.FLAG_FEC or (if (isMuted) ProtocolConstants.FLAG_MUTED else 0)
                BmicPacket(ProtocolConstants.TYPE_AUDIO_OPUS, flags, seq, tsMs, opusOut.copyOf(encodedLen))
            }

            val encUs = (SystemClock.elapsedRealtimeNanos() - tEnc0) / 1000L
            lastEncodeUs = if (lastEncodeUs == 0L) encUs else (lastEncodeUs * 7 + encUs) / 8

            onEncodedPacket(pkt, rms, lastEncodeUs)
        }
    }
}

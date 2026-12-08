package myst.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Microphone -> AAC-LC (16 kHz mono, one frame = 1024 samples = 64 ms) and AAC -> speaker. Everything stays in memory:
 * no MediaRecorder, no files, queues are dropped when playback ends. AAC is used because every Android version has an
 * encoder for it (Opus encoding via MediaCodec is only guaranteed from Android 10).
 */
open class AudioEngine {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 1024
        private const val VOICE_COMMUNICATION = 7          // AudioSource.VOICE_COMMUNICATION: echo cancellation, speech tuning
        private val AAC_LC_16K_MONO_CONFIG = byteArrayOf(0x14, 0x08) // AudioSpecificConfig: object 2, 16 kHz (index 8), 1 channel
    }

    @Volatile private var capturing = false
    private var captureThread: Thread? = null

    private val playQueue = LinkedBlockingQueue<ByteArray>(256)
    private var playThread: Thread? = null

    /** Starts capturing; [onFrame] receives one encoded AAC frame at a time on the capture thread. Needs RECORD_AUDIO. */
    @SuppressLint("MissingPermission")
    @Synchronized
    open fun startCapture(onFrame: (ByteArray) -> Unit): Boolean {
        if (capturing) return true
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, FRAME_SAMPLES * 2 * 4))
        } catch (_: Exception) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        val enc = try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_SAMPLES * 2)
            }
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
        } catch (_: Exception) { rec.release(); return false }
        capturing = true
        captureThread = Thread({ captureLoop(rec, enc, onFrame) }, "myst-capture").also { it.start() }
        return true
    }

    /** Stops capture and waits for the capture thread, so no frame is delivered after this returns. */
    @Synchronized
    open fun stopCapture() {
        capturing = false
        captureThread?.let { try { it.join(1000) } catch (_: InterruptedException) { } }
        captureThread = null
    }

    private fun captureLoop(rec: AudioRecord, enc: MediaCodec, onFrame: (ByteArray) -> Unit) {
        val pcm = ShortArray(FRAME_SAMPLES)
        val info = MediaCodec.BufferInfo()
        var ptsUs = 0L
        try {
            rec.startRecording()
            while (capturing) {
                var read = 0
                while (read < FRAME_SAMPLES && capturing) {
                    val n = rec.read(pcm, read, FRAME_SAMPLES - read)
                    if (n <= 0) { capturing = false; break }
                    read += n
                }
                if (read < FRAME_SAMPLES) break
                val inIdx = enc.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = enc.getInputBuffer(inIdx) ?: continue
                    buf.clear()
                    buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, 0, FRAME_SAMPLES)
                    enc.queueInputBuffer(inIdx, 0, FRAME_SAMPLES * 2, ptsUs, 0)
                    ptsUs += 1_000_000L * FRAME_SAMPLES / SAMPLE_RATE
                }
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(info, 0)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIdx < 0) continue // format/buffers changed
                    if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val ob = enc.getOutputBuffer(outIdx)
                        if (ob != null) {
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            val frame = ByteArray(info.size)
                            ob.get(frame)
                            onFrame(frame)
                        }
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                }
            }
        } catch (_: Exception) {
            // device refused audio: the caller notices that no frames arrive
        } finally {
            capturing = false
            try { rec.stop() } catch (_: Exception) { }
            rec.release()
            try { enc.stop() } catch (_: Exception) { }
            enc.release()
        }
    }

    /** Queues received AAC frames for immediate playback. Dropped (not stored) if the queue is full. */
    open fun play(frames: List<ByteArray>) {
        for (f in frames) playQueue.offer(f)
        ensurePlayThread()
    }

    @Synchronized
    private fun ensurePlayThread() {
        if (playThread?.isAlive == true) return
        playThread = Thread({ playLoop() }, "myst-playback").also { it.start() }
    }

    private fun playLoop() {
        var dec: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(AAC_LC_16K_MONO_CONFIG))
            }
            dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also {
                it.configure(format, null, null, 0)
                it.start()
            }
            val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(max(minBuf, FRAME_SAMPLES * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            val info = MediaCodec.BufferInfo()
            var ptsUs = 0L
            while (true) {
                val au = playQueue.poll(3, TimeUnit.SECONDS) ?: break   // idle: close everything
                val inIdx = dec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = dec.getInputBuffer(inIdx) ?: continue
                    buf.clear(); buf.put(au)
                    dec.queueInputBuffer(inIdx, 0, au.size, ptsUs, 0)
                    ptsUs += 1_000_000L * FRAME_SAMPLES / SAMPLE_RATE
                }
                while (true) {
                    val outIdx = dec.dequeueOutputBuffer(info, 5_000)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIdx < 0) continue
                    if (info.size > 0) {
                        val ob = dec.getOutputBuffer(outIdx)
                        if (ob != null) {
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            val pcm = ByteArray(info.size)
                            ob.get(pcm)
                            track.write(pcm, 0, pcm.size)
                        }
                    }
                    dec.releaseOutputBuffer(outIdx, false)
                }
            }
        } catch (_: Exception) {
            // unsupported codec or audio route: nothing to do
        } finally {
            playQueue.clear()
            try { track?.stop() } catch (_: Exception) { }
            track?.release()
            try { dec?.stop() } catch (_: Exception) { }
            dec?.release()
        }
    }

    /** Panic wipe / shutdown: stop everything and drop queued audio. */
    open fun shutdown() { stopCapture(); playQueue.clear() }
}

package ai.muse.gadgeteverywhere

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Realtime call audio for the upstream VoiceCall/VideoCall: mic in as
 * PCM16 mono 24 kHz frames, speaker out from PCM16 mono 24 kHz.
 * Mic source selection prefers a remote/headset/USB input over the TV's
 * built-in mic (echo). Resampling to 24 kHz is linear; upstream does the
 * 24<->48 kHz work for the video path itself.
 */
object CallAudio {
    const val SAMPLE_RATE = 24000
    private const val FRAME_SAMPLES = 480 // 20 ms at 24 kHz

    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var captureThread: Thread? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var focusRequest: AudioFocusRequest? = null
    private val micQueue = LinkedBlockingQueue<ByteArray>(250) // ~5 s
    @Volatile var micInfo: JSONObject = JSONObject().put("state", "idle")
        private set
    @Volatile var levelRms: Int = 0
        private set
    @Volatile var muted: Boolean = false
    // Playback jitter buffer (Phase 9): network writes land in a queue,
    // a dedicated urgent-audio thread feeds AudioTrack with blocking
    // writes. Direct non-blocking writes from the network thread with a
    // 100ms deadline dropped audio = crackly/breaking voice on TCL.
    private val speakerQueue = LinkedBlockingQueue<ByteArray>(250) // ~5 s cap
    @Volatile private var speakerThread: Thread? = null
    @Volatile var underruns: Long = 0; private set
    @Volatile var droppedFrames: Long = 0; private set
    @Volatile var plcFrames: Long = 0; private set

    fun inputDevices(context: Context): JSONArray {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val out = JSONArray()
        for (device in audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            out.put(
                JSONObject().put("id", device.id).put("type", device.type)
                    .put("name", device.productName?.toString())
                    .put("kind", kindOf(device)),
            )
        }
        return out
    }

    private fun kindOf(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "bluetooth"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        else -> "other"
    }

    private fun pickDevice(context: Context, source: String): AudioDeviceInfo? {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        if (inputs.isEmpty()) return null
        val wanted = when (source) {
            "remote" -> listOf("bluetooth", "usb", "wired", "other", "builtin")
            "bluetooth" -> listOf("bluetooth")
            "usb" -> listOf("usb")
            "builtin" -> listOf("builtin")
            else -> listOf("bluetooth", "usb", "wired", "builtin", "other") // auto
        }
        for (kind in wanted) inputs.firstOrNull { kindOf(it) == kind }?.let { return it }
        return if (source == "auto" || source == "remote") inputs.first() else null
    }

    /** Start capture. Returns info JSON; throws with a readable reason. */
    fun startMic(context: Context, source: String): JSONObject {
        stopMic()
        check(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "microphone permission not granted; open the call screen once to grant it" }
        val device = pickDevice(context, source)
        var chosenRate = 0
        var record: AudioRecord? = null
        for (rate in listOf(24000, 48000, 16000, 44100)) {
            val min = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min <= 0) continue
            val candidate = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, rate / 5),
                )
            } catch (_: Exception) {
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                record = candidate
                chosenRate = rate
                break
            }
            candidate?.release()
        }
        val rec = record ?: throw IllegalStateException(
            "no usable microphone (source=$source); remote mic may need the assistant button held, " +
                "or pair a Bluetooth/USB mic",
        )
        if (device != null && Build.VERSION.SDK_INT >= 23) {
            try { rec.preferredDevice = device } catch (_: Exception) {}
        }
        micQueue.clear()
        recorder = rec
        rec.startRecording()
        check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            rec.release(); recorder = null
            "microphone refused to start (another app may hold it)"
        }
        micInfo = JSONObject()
            .put("state", "capturing").put("source_requested", source)
            .put("device_kind", device?.let { kindOf(it) } ?: "default")
            .put("device_name", device?.productName?.toString())
            .put("capture_rate", chosenRate).put("output_rate", SAMPLE_RATE)
        val thread = Thread({ captureLoop(rec, chosenRate) }, "muse-call-mic")
        thread.isDaemon = true
        thread.priority = Thread.MAX_PRIORITY
        captureThread = thread
        thread.start()
        return JSONObject(micInfo.toString())
    }

    private fun captureLoop(rec: AudioRecord, rate: Int) {
        android.os.Process.setThreadPriority(
            android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frameSamplesIn = rate / 50 // 20 ms
        val buffer = ShortArray(frameSamplesIn)
        var previous = 0
        while (recorder === rec) {
            var filled = 0
            while (filled < frameSamplesIn && recorder === rec) {
                val read = rec.read(buffer, filled, frameSamplesIn - filled)
                if (read < 0) break // ERROR_* : device gone or stopped
                if (read == 0) { Thread.sleep(2); continue }
                filled += read
            }
            if (filled <= 0) break
            val resampled = resample(buffer, filled, rate, SAMPLE_RATE, previous)
            previous = buffer[filled - 1].toInt()
            val pcm = ByteArray(resampled.size * 2)
            var sum = 0L
            for (i in resampled.indices) {
                val v = resampled[i].toInt()
                pcm[i * 2] = (v and 0xFF).toByte()
                pcm[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                sum += v.toLong() * v
            }
            levelRms = kotlin.math.sqrt(sum.toDouble() / resampled.size.coerceAtLeast(1)).toInt()
            if (!micQueue.offer(pcm)) {
                micQueue.poll() // drop oldest; realtime beats completeness
                micQueue.offer(pcm)
            }
        }
    }

    private fun resample(input: ShortArray, count: Int, from: Int, to: Int, previous: Int): ShortArray {
        if (from == to) return input.copyOf(count)
        val outCount = FRAME_SAMPLES
        val out = ShortArray(outCount)
        for (i in 0 until outCount) {
            val pos = i.toDouble() * from / to
            val idx = pos.toInt()
            val frac = pos - idx
            val a = if (idx == 0) previous else input[(idx - 1).coerceAtMost(count - 1)].toInt()
            val b = input[idx.coerceAtMost(count - 1)].toInt()
            out[i] = (a + (b - a) * frac).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /** Next 20 ms PCM24k frame, or silence on timeout (keeps endpointing alive). */
    fun readFrame(timeoutMs: Long): ByteArray {
        val frame = micQueue.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: ByteArray(FRAME_SAMPLES * 2)
        return if (muted) ByteArray(frame.size) else frame
    }

    fun stopMic() {
        val rec = recorder
        recorder = null
        captureThread = null
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        micQueue.clear()
        levelRms = 0
        micInfo = JSONObject().put("state", "idle")
    }

    // ---- speaker ------------------------------------------------------------
    fun startSpeaker(context: Context) {
        stopSpeaker()
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (Build.VERSION.SDK_INT >= 26) {
            // Duck, never pause the show (Phase 18 corner modal).
            val builder = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
            if (Build.VERSION.SDK_INT >= 26) builder.setWillPauseWhenDucked(false)
            val request = builder.build()
            focusRequest = request
            audio.requestAudioFocus(request)
        }
        val min = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(SAMPLE_RATE)
        val created = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(min, SAMPLE_RATE * 2)) // ~1 s hardware buffer
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = created
        speakerQueue.clear(); underruns = 0; droppedFrames = 0; plcFrames = 0
        created.play()
        val thread = Thread({ speakerLoop(created) }, "muse-call-speaker")
        thread.isDaemon = true
        thread.priority = Thread.MAX_PRIORITY
        speakerThread = thread
        thread.start()
    }

    private fun speakerLoop(track: AudioTrack) {
        android.os.Process.setThreadPriority(
            android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        var primed = false
        var lastFrame: ByteArray? = null
        while (this.track === track) {
            // Prime ~160ms before first write so jitter doesn't starve
            // the track; re-prime after any underrun (PLC silence).
            if (!primed) {
                var waited = 0
                while (speakerQueue.size < 8 && this.track === track && waited < 400) {
                    Thread.sleep(10); waited += 10
                }
                primed = true
            }
            val frame = speakerQueue.poll(60, TimeUnit.MILLISECONDS)
            if (frame == null) {
                if (this.track === track) {
                    underruns++; plcFrames++
                    // PLC: attenuated last-frame repeat beats harsh
                    // digital-silence gaps on packet loss.
                    val plc = lastFrame?.let { prev ->
                        val out = ByteArray(prev.size)
                        var i = 0
                        while (i + 1 < prev.size) {
                            val v = ((prev[i + 1].toInt() shl 8) or
                                (prev[i].toInt() and 0xFF)) / 2
                            out[i] = (v and 0xFF).toByte()
                            out[i + 1] = ((v shr 8) and 0xFF).toByte()
                            i += 2
                        }
                        out
                    } ?: ByteArray(FRAME_SAMPLES * 2)
                    try { track.write(plc, 0, plc.size) } catch (_: Exception) {}
                    primed = false
                }
                continue
            }
            lastFrame = frame
            var written = 0
            while (written < frame.size && this.track === track) {
                val n = try { track.write(frame, written, frame.size - written) }
                        catch (_: Exception) { -1 }
                if (n <= 0) break
                written += n
            }
        }
    }

    fun speakerStats(): JSONObject {
        // Jitter prime (~160 ms) + queued 20 ms frames = audio lag the
        // avatar mouth must be delayed by (AvSync).
        AvSync.audioPipelineMs = 160L + speakerQueue.size * 20L
        return JSONObject()
        .put("underruns", underruns).put("plc_frames", plcFrames)
        .put("dropped_frames", droppedFrames)
        .put("queued_frames", speakerQueue.size)
        .put("audio_pipeline_ms", AvSync.audioPipelineMs)
        .put("av_compensation_ms", AvSync.compensationMs())
        .put("av_perceived_offset_ms", AvSync.perceivedOffsetMs())
    }

    /** Enqueue only; never blocks/drops on the network thread. */
    fun writeSpeaker(pcm: ByteArray): Int {
        if (track == null) return 0
        if (!speakerQueue.offer(pcm.copyOf())) {
            speakerQueue.poll(); droppedFrames++ // drop oldest, stay realtime
            speakerQueue.offer(pcm.copyOf())
        }
        return pcm.size
    }

    fun flushSpeaker(): Int {
        speakerQueue.clear()
        val current = track ?: return 0
        return try {
            current.pause(); current.flush(); current.play()
            1
        } catch (_: Exception) {
            0
        }
    }

    fun stopSpeaker(context: Context? = null) {
        val current = track
        track = null
        speakerThread = null
        speakerQueue.clear()
        try { current?.stop() } catch (_: Exception) {}
        try { current?.release() } catch (_: Exception) {}
        if (context != null && Build.VERSION.SDK_INT >= 26) {
            focusRequest?.let {
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                try { audio.abandonAudioFocusRequest(it) } catch (_: Exception) {}
            }
        }
        focusRequest = null
    }
}

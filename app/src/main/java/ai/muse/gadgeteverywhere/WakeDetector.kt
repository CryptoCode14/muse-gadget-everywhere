package ai.muse.gadgeteverywhere

/**
 * True "Hey Muse" wake-word detector: the upstream Muse Gadget SDK
 * runner (ExecuTorch ESP-NN int8 model + TFLite Micro microfrontend,
 * Apache-2.0) compiled unmodified into libmusewake.so by
 * scripts/build-wakeword-android.sh in CI, bridged by wake_jni.cpp.
 *
 * 16 kHz mono s16 in, wake event out; smoothing, threshold and the 2 s
 * refractory period are inside the runner. Sensitivity cutoffs:
 * low 0.26 / default 0.22 / high 0.13.
 *
 * If the native library is missing for this ABI (e.g. a dev build
 * without the CI native step), [available] is false and WakeService
 * falls back to the labeled VAD trigger — never faked as wake word.
 */
object WakeDetector {
    const val SENSITIVITY_LOW = 0
    const val SENSITIVITY_DEFAULT = 1
    const val SENSITIVITY_HIGH = 2

    val available: Boolean = try {
        System.loadLibrary("musewake")
        true
    } catch (_: Throwable) {
        false
    }

    fun sensitivityName(value: Int): String = when (value) {
        SENSITIVITY_LOW -> "low"
        SENSITIVITY_HIGH -> "high"
        else -> "default"
    }

    fun cutoff(value: Int): Double = when (value) {
        SENSITIVITY_LOW -> 0.26
        SENSITIVITY_HIGH -> 0.13
        else -> 0.22
    }

    /** modelPath null = embedded hey_muse.pte; else custom .pte slot. */
    fun create(sensitivity: Int, modelPath: String?): Boolean =
        available && try {
            nativeCreate(sensitivity, modelPath)
        } catch (_: Throwable) {
            false
        }

    /** Returns true on wake. Feed ~20 ms (320-frame) chunks. */
    fun feed(pcm: ShortArray, frames: Int): Boolean =
        available && try {
            nativeFeed(pcm, frames) == 1
        } catch (_: Throwable) {
            false
        }

    fun ok(): Boolean = available && try { nativeOk() } catch (_: Throwable) { false }
    fun lastScore(): Float = if (available) nativeLastScore() else 0f
    fun peakScore(): Float = if (available) nativePeakScore() else 0f
    fun reset() { if (available) try { nativeReset() } catch (_: Throwable) {} }
    fun destroy() { if (available) try { nativeDestroy() } catch (_: Throwable) {} }

    private external fun nativeCreate(sensitivity: Int, modelPath: String?): Boolean
    private external fun nativeFeed(pcm: ShortArray, frames: Int): Int
    private external fun nativeReset()
    private external fun nativeOk(): Boolean
    private external fun nativeLastScore(): Float
    private external fun nativePeakScore(): Float
    private external fun nativeDestroy()
}

/** Live wake status for tv.wake: what detector is actually running. */
object WakeState {
    @Volatile var listening: Boolean = false
    @Volatile var detector: String = "off" // sdk_hey_muse | custom_model | vad_trigger | off
    @Volatile var sensitivity: Int = WakeDetector.SENSITIVITY_DEFAULT
    @Volatile var lastTriggerMs: Long = 0
    @Volatile var lastScore: Float = 0f
    @Volatile var peakScore: Float = 0f
    @Volatile var triggers: Int = 0
    @Volatile var startedMs: Long = 0
    @Volatile var micSource: String = ""
    @Volatile var micRms: Int = 0
    @Volatile var lastError: String = ""

    fun onTrigger(score: Float) {
        lastTriggerMs = System.currentTimeMillis()
        lastScore = score
        triggers++
    }
}

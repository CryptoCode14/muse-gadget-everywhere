package ai.muse.gadgeteverywhere

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.chaquo.python.Python
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * The assistant session state machine (Phase 18 scrap-and-rebuild).
 *
 * One session, two surfaces, never an activity takeover:
 *  - HOME:   the dashboard stage avatar is the face; talking answers
 *            in place. No click-live-call, no second click.
 *  - CORNER: Hey Muse over another app. Avatar fades in top-left as
 *            a modal overlay, acts, thumbs-up + strip, fades out.
 *            The show underneath is never paused (ducking focus only)
 *            and no activity is ever started.
 *  - IDLE:   wake detector owns the mic.
 *
 * Latency stamps are first-class: wake -> corner shown -> call live
 * -> last command executed, exposed in status/health so the <5s
 * talk-to-act budget is measured, not vibes.
 */
/** Pure session logic, zero Android deps (unit-tested on JVM). */
object SessionLogic {
    enum class Mode { IDLE, HOME, CORNER }
    fun nextMode(current: SessionLogic.Mode, homeVisible: Boolean): SessionLogic.Mode =
        if (current != SessionLogic.Mode.IDLE) current
        else if (homeVisible) SessionLogic.Mode.HOME else SessionLogic.Mode.CORNER
    fun wakeToLiveMs(wakeAt: Long, liveAt: Long): Long =
        if (wakeAt > 0 && liveAt >= wakeAt) liveAt - wakeAt else -1
    fun shouldFadeCorner(mode: SessionLogic.Mode, callState: String,
                         commandDoneAt: Long, now: Long): Boolean =
        mode == SessionLogic.Mode.CORNER && callState == "live" &&
            commandDoneAt > 0 && now - commandDoneAt > 6_000
}

object AssistantSession {

    @Volatile var mode: SessionLogic.Mode = SessionLogic.Mode.IDLE; private set
    @Volatile var callState: String = "idle"; private set
    @Volatile var wakeAtMs: Long = 0; private set
    @Volatile var surfaceAtMs: Long = 0; private set
    @Volatile var liveAtMs: Long = 0; private set
    @Volatile var lastCommandAtMs: Long = 0; private set
    @Volatile var lastCommand: String = ""; private set
    @Volatile var lastCommandMs: Long = 0; private set
    @Volatile var commandCount: Int = 0; private set

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var polling = false
    @Volatile private var commandDoneAtMs: Long = 0
    @Volatile private var generation: Int = 0
    @Volatile private var startedAtMs: Long = 0

    fun homeVisible(): Boolean =
        GadgetApplication.visibleActivity.get() is HomeActivity

    /** Wake-word entry: surface first (avatar appears), then join. */
    fun startFromWake(context: Context) {
        wakeAtMs = System.currentTimeMillis()
        start(context, SessionLogic.nextMode(mode, homeVisible()))
    }

    /** Talk button / assistant button entry. One press, talking. */
    fun startTalk(context: Context) {
        if (wakeAtMs == 0L || mode == SessionLogic.Mode.IDLE)
            wakeAtMs = System.currentTimeMillis()
        start(context, SessionLogic.nextMode(mode, homeVisible()))
    }

    @Synchronized
    fun start(context: Context, target: SessionLogic.Mode) {
        val app = context.applicationContext
        if (mode != SessionLogic.Mode.IDLE) { // already talking; just re-surface
            if (mode == SessionLogic.Mode.CORNER) main.post { AvatarPip.show(app) }
            return
        }
        mode = target; generation++
        startedAtMs = System.currentTimeMillis()
        liveAtMs = 0; commandDoneAtMs = 0
        callState = "connecting"
        // Surface BEFORE the network join: the avatar is there while
        // the call connects, not after. Corner shows the presence
        // orb until live frames replace it (never a hollow circle).
        main.post {
            if (target == SessionLogic.Mode.CORNER) AvatarPip.show(app)
            surfaceAtMs = System.currentTimeMillis()
        }
        val idleTimeout = if (target == SessionLogic.Mode.CORNER) 14 else 60
        invoke(app, "voice.call", JSONObject()
            .put("action", "start").put("video", true)
            .put("screen", false)
            .put("pip", target == SessionLogic.Mode.CORNER)
            .put("idle_timeout_s", idleTimeout)) { result ->
            if (result.optBoolean("ok", true) == false) end(app, restartWake = true)
            else poll(app)
        }
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        // Fade now; restart wake only after the call mic is released
        // (stop dispatched + settle), never fight for the mic.
        invoke(app, "voice.call", JSONObject().put("action", "stop")) {
            main.postDelayed({ WakeService.startIfEnabled(app) }, 700)
        }
        end(app, restartWake = false)
    }

    /** A gadget command executed during a session (DeviceBridge hook):
     *  thumbs-up confirmation in the corner, strip handled by the
     *  command itself (volume). Starts the corner fade clock. */
    fun onCommandExecuted(context: Context, command: String, tookMs: Long) {
        lastCommand = command; lastCommandMs = tookMs
        lastCommandAtMs = System.currentTimeMillis()
        commandCount++
        if (mode == SessionLogic.Mode.CORNER) {
            commandDoneAtMs = lastCommandAtMs
            main.post { AvatarPip.showThumbsUp(context.applicationContext) }
        }
    }

    private fun poll(app: Context) {
        if (polling) return
        polling = true
        val gen = generation
        val tick = object : Runnable {
            override fun run() {
                if (mode == SessionLogic.Mode.IDLE || gen != generation) { polling = false; return }
                invoke(app, "voice.call",
                    JSONObject().put("action", "status")) { result ->
                    val state = result.optJSONObject("payload")
                        ?.optString("state")?.ifEmpty { callState } ?: callState
                    if (state == "live" && liveAtMs == 0L)
                        liveAtMs = System.currentTimeMillis()
                    callState = state
                    val now = System.currentTimeMillis()
                    when {
                        // Orphan guard: never leave a corner orb hanging
                        // on a call that never connects.
                        liveAtMs == 0L &&
                            now - startedAtMs > 25_000 -> stop(app)
                        state == "idle" || state == "error" ->
                            end(app, restartWake = true)
                        SessionLogic.shouldFadeCorner(mode, state, commandDoneAtMs, now) ->
                            stop(app) // acted, confirmed, fade out
                        else -> main.postDelayed(this, 400)
                    }
                }
            }
        }
        main.post(tick)
    }

    @Synchronized
    private fun end(app: Context, restartWake: Boolean) {
        if (mode == SessionLogic.Mode.IDLE) return // idempotent
        val was = mode
        mode = SessionLogic.Mode.IDLE; callState = "idle"; polling = false
        if (was == SessionLogic.Mode.CORNER) main.post { AvatarPip.hide(app) }
        if (restartWake) main.postDelayed(
            { WakeService.startIfEnabled(app) }, 700)
    }

    /** Python invoke off the main thread; callback on main. */
    internal fun invoke(app: Context, command: String, params: JSONObject,
                        done: (JSONObject) -> Unit) {
        worker.execute {
            val result = try {
                Startup.ensurePython(app)
                JSONObject(Python.getInstance().getModule("androidtv.service")
                    .callAttr("invoke", command, params.toString()).toString())
            } catch (_: Exception) {
                JSONObject().put("ok", false)
            }
            main.post { done(result) }
        }
    }

    fun status(): JSONObject = JSONObject()
        .put("mode", mode.name.lowercase())
        .put("call_state", callState)
        .put("wake_to_surface_ms",
            if (wakeAtMs > 0 && surfaceAtMs >= wakeAtMs) surfaceAtMs - wakeAtMs else -1)
        .put("wake_to_live_ms", SessionLogic.wakeToLiveMs(wakeAtMs, liveAtMs))
        .put("last_command", lastCommand)
        .put("last_command_ms", lastCommandMs)
        .put("command_count", commandCount)
}

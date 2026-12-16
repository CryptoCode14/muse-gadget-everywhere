"""Realtime voice/video call with Muse, native on the TV.

Mirrors upstream `musegadget voice-call --live` (cli.cmd_voice_call) but with
Android audio: mic PCM16 mono 24 kHz from the Kotlin bridge (remote /
Bluetooth / USB / built-in, resampled there), speaker PCM24k back through
AudioTrack, and the H.264 avatar into CallActivity's MediaCodec when the
video path and libopus are available. Upstream SDK stays unmodified; this
module only adapts its session/call objects to Android.

Voice-only mode needs no libopus (PCM over the Noise transport). Video mode
needs libopus for SRTP Opus; the fork bundles it per ABI and preloads it
here, falling back to voice-only with an honest status if it cannot load.
Wake word: true SDK Hey Muse detector in WakeService (tv.wake controls it).
"""

from __future__ import annotations

import asyncio
import json
import threading
import time

_lock = threading.Lock()
_start_lock = threading.Lock()
_state = {"state": "idle", "detail": "", "started_at": None, "video": False,
          "mic": None, "reason": None, "wake_word": "sdk_hey_muse_via_tv_wake",
          "transcript": "", "transcript_done": "", "working": False}
_thread: threading.Thread | None = None
_loop: asyncio.AbstractEventLoop | None = None
_task: asyncio.Task | None = None
_bridge = None


def _set(**kw):
    with _lock:
        _state.update(kw)


def _snapshot(bridge=None):
    with _lock:
        snap = dict(_state)
    if bridge is not None:
        try:
            mic = json.loads(str(bridge.callMicInfo()))
            snap["mic"] = mic
            snap["level_rms"] = mic.get("level_rms", 0)
            snap["audio"] = json.loads(str(bridge.callSpeakerStats()))
            snap["video_stats"] = json.loads(str(bridge.callVideoStats()))
            snap["session"] = json.loads(str(bridge.callSessionStats()))
            snap["bridge_error"] = None
        except Exception as exc:
            snap["bridge_error"] = type(exc).__name__
    return snap


class _AndroidSource:
    """Async iterator of 20 ms PCM24k frames from the Kotlin mic queue."""

    def __init__(self, bridge):
        self._bridge = bridge

    def __aiter__(self):
        return self

    async def __anext__(self):
        frame = await asyncio.to_thread(self._bridge.callMicRead, 200)
        return bytes(frame)


class _AndroidOutput:
    def __init__(self, bridge):
        self._bridge = bridge

    def write(self, pcm: bytes) -> int:
        return int(self._bridge.callSpeakerWrite(pcm))

    def flush(self) -> int:
        return int(self._bridge.callSpeakerFlush())

    def close(self):
        try:
            self._bridge.callSpeakerStop()
        except Exception:
            pass


class _AndroidVideo:
    def __init__(self, bridge):
        self._bridge = bridge
        self.units = 0

    @property
    def needs_keyframe(self):
        # Renderer dropped to a clean slate; SDK sends PLI keyframe.
        try:
            return bool(self._bridge.callVideoNeedsKeyframe())
        except Exception:
            return False

    def write_unit(self, unit: bytes):
        self.units += 1
        self._bridge.callVideoUnit(unit)


def _preload_libopus(bridge) -> bool:
    """Make upstream rtc.opus find the bundled libopus, if present."""
    import ctypes
    import os
    try:
        from musegadget.rtc import opus as rtc_opus
        rtc_opus.ensure_available()
        return True
    except Exception:
        pass
    try:
        native_dir = str(bridge.nativeLibraryDir())
        for name in ("libopus.so", "libopus.so.0"):
            path = os.path.join(native_dir, name)
            if os.path.exists(path):
                lib = ctypes.CDLL(path, mode=ctypes.RTLD_GLOBAL)
                from musegadget.rtc import opus as rtc_opus
                rtc_opus._lib = lib  # adapter shim; upstream files untouched
                rtc_opus.ensure_available()
                return True
    except Exception:
        pass
    return False


async def _run_call(bridge, params):
    from musegadget import __version__, config, identity, muse_api, server_hosts, tls
    from musegadget.link_client import DeviceDescription, LinkSession
    from musegadget.voice_call import TRANSPORT_READY_TIMEOUT_S, VoiceCall

    tls.client_context()
    pairing = config.load_json(config.PAIRING_FILE)
    if not pairing or not pairing.get("access_token"):
        raise ConnectionError("not paired; pair the gadget first")
    ident = identity.load_or_create()
    node_id = ident.paired_node_id(pairing)
    if node_id is None:
        raise ConnectionError("pairing belongs to another identity; pair again")
    vms, status = await asyncio.wait_for(
        asyncio.to_thread(
            muse_api.fetch_vms_with_status, pairing["access_token"],
            muse_api.api_root(pairing.get("api_url_v2", "")),
        ), muse_api.FETCH_TIMEOUT_S)
    if status != 200:
        raise ConnectionError("VM lookup failed; refresh the paired device credentials")
    vm_id_param = params.get("vm_id")
    if vm_id_param:
        matches = [vm for vm in vms if muse_api.vm_session_id(vm) == vm_id_param]
    else:
        matches = list(vms)
    if len(matches) != 1:
        ids = [muse_api.vm_session_id(vm) for vm in vms]
        raise ValueError(
            f"need exactly one leased VM, found {len(matches)}; pass vm_id from {ids}")
    vm = matches[0]
    owner = config.pairing_owner(pairing)
    session = LinkSession(
        noise_host=server_hosts.noise_host(pairing.get("noise_host")),
        vm_id=muse_api.vm_session_id(vm),
        vm_auth_token=vm["vm_auth_token"],
        app_id="hatch-web",
        register_device=False,
        device=DeviceDescription(node_id, "Muse voice", __version__, {}),
        run_command=lambda *unused: {"ok": False, "error": "unsupported command"},
        owner_guard=lambda: config.pairing_is(owner),
    )
    want_video = bool(params.get("video", True))
    video = None
    if want_video and _preload_libopus(bridge):
        video = _AndroidVideo(bridge)
    elif want_video:
        _set(detail="libopus unavailable; voice-only call")
    def _on_event(event):
        # Live transcripts for the TV stage (SDK on_event stream).
        name = type(event).__name__
        if name == "TranscriptDelta":
            with _lock:
                _state["transcript"] = (_state.get("transcript", "") + event.text)[-1200:]
        elif name == "TranscriptDone":
            _set(transcript=event.text[-1200:], transcript_done=event.text[-1200:])
        elif name == "ResponseStarted":
            _set(transcript="")
        elif name == "Working":
            _set(working=bool(event.working))

    options = dict(
        device_id=node_id,
        half_duplex=not bool(params.get("full_duplex", False)),
        idle_timeout=min(300.0, max(5.0, float(params.get("idle_timeout_s", 60)))),
        overall_timeout=1800,
    )
    if video is None:
        # VoiceCall streams transcript events; VideoCall (upstream)
        # has no on_event hook yet — transcript stays voice-only there.
        call = VoiceCall(session, on_event=_on_event, **options)
    else:
        from musegadget.video_call import VideoCall
        call = VideoCall(session, video_output=video, **options)
    stop = asyncio.Event()
    connection = asyncio.create_task(session.run(stop))
    try:
        await session.wait_transport_ready(TRANSPORT_READY_TIMEOUT_S)
        _set(state="live", video=video is not None,
             detail="avatar video on" if video is not None else "voice only")
        return await call.run(_AndroidSource(bridge), _AndroidOutput(bridge),
                              realtime_input=True)
    finally:
        stop.set()
        try:
            await asyncio.wait_for(connection, 3)
        except Exception:
            connection.cancel()
            await asyncio.gather(connection, return_exceptions=True)


def _thread_main(bridge, params):
    global _loop, _task
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)
    with _lock:
        _loop = loop
    try:
        _task = loop.create_task(_run_call(bridge, params))
        reason = loop.run_until_complete(_task)
        _set(state="idle", reason=str(reason), detail="call ended")
    except asyncio.CancelledError:
        _set(state="idle", reason="stopped", detail="call stopped")
    except Exception as exc:
        _set(state="error", reason=f"{type(exc).__name__}: {exc}", detail="call failed")
    finally:
        try:
            bridge.callMicStop()
        except Exception:
            pass
        try:
            bridge.callSpeakerStop()
        except Exception:
            pass
        try:
            bridge.callVideoStop()
        except Exception:
            pass
        with _lock:
            _loop = None
            _task = None
        loop.close()


def run_voice_call(bridge, params: dict):
    from musegadget.executor import error, ok
    global _thread, _bridge
    action = params.get("action")
    if action == "status":
        return ok(_snapshot(bridge))
    if action == "inputs":
        try:
            return ok({"status": "confirmed",
                       "inputs": json.loads(str(bridge.callInputs()))})
        except Exception as exc:
            return error(f"input list failed: {type(exc).__name__}")
    if action == "pip":
        enabled = bool(params.get("enabled", True))
        try:
            shown = bool(bridge.callPip(enabled))
        except Exception as exc:
            return error(f"pip failed: {type(exc).__name__}")
        if enabled and not shown:
            return error("corner view needs the overlay grant on the TV")
        return ok({"status": "confirmed", "pip": enabled})
    if action == "stop":
        with _lock:
            loop, task = _loop, _task
        if loop is not None and task is not None and not loop.is_closed():
            try:
                loop.call_soon_threadsafe(task.cancel)
            except RuntimeError:
                return ok({"status": "confirmed", "state": "idle"})
            return ok({"status": "dispatched", "state": "stopping"})
        return ok({"status": "confirmed", "state": "idle"})
    if action != "start":
        return error(f"unknown voice.call action: {action!r}")
    if not _start_lock.acquire(blocking=False):
        return ok({"status": "confirmed", **_snapshot(bridge)})
    try:
        return _start_locked(bridge, params)
    finally:
        _start_lock.release()


def _start_locked(bridge, params):
    from musegadget.executor import error, ok
    global _thread, _bridge
    with _lock:
        alive = _thread is not None and _thread.is_alive()
    if alive:
        return ok({"status": "confirmed", **_snapshot(bridge)})
    source = params.get("mic_source") or "auto"
    if source not in ("auto", "remote", "builtin", "bluetooth", "usb"):
        return error("mic_source must be auto, remote, builtin, bluetooth or usb")
    # Phase 18: a call NEVER opens an activity by default. Home
    # stage or top-left corner modal only; screen=true is legacy
    # opt-in. The show underneath keeps playing (ducking focus).
    try:
        if params.get("screen"):
            bridge.callScreen(bool(params.get("video", True)))
        if params.get("pip", not params.get("screen")):
            bridge.callPip(True)
    except Exception:
        pass
    try:
        mic = json.loads(str(bridge.callMicStart(source)))
        bridge.callSpeakerStart()
    except Exception as exc:
        try:
            bridge.callMicStop()
        except Exception:
            pass
        return error(f"mic start failed: {exc}")
    _bridge = bridge
    _set(state="connecting", detail="opening call", started_at=int(time.time()),
         video=bool(params.get("video", True)), mic=mic, reason=None)
    _thread = threading.Thread(target=_thread_main, args=(bridge, dict(params)),
                               name="muse-voice-call", daemon=True)
    _thread.start()
    return ok({"status": "dispatched", "state": "connecting", "mic": mic,
               "note": "poll voice.call status; live means audio is flowing"})


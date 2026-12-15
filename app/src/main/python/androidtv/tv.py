"""tv.* commands: Muse controls the dongle it lives on.

tv.launch starts apps via intents (no root: starting exported activities is a
normal app capability). tv.cast drives Cast receivers with PyChromecast,
defaulting to this dongle's own address (Cast-to-self) but accepting any LAN
host, so the gadget doubles as a Cast remote.

PyChromecast ships in the pip block; the import stays lazy so a broken
install degrades to a readable error instead of killing the service.
"""

from __future__ import annotations

TV_COMMAND_SPECS = {
    "tv.launch": {
        "description": (
            "Launch an app on this Android TV by package name "
            "(com.google.android.youtube.tv) or open an HTTP(S) URL."
        ),
        "required": {
            "target": {"type": "string", "description": "Package name or HTTP(S) URL."},
        },
        "optional": {},
    },
    "tv.cast": {
        "description": (
            "Control a Google Cast receiver: read status, play/pause/stop, set "
            "volume, or play a media URL. Defaults to this dongle itself."
        ),
        "timeout_ms": 60000,
        "required": {
            "action": {
                "type": "string",
                "description": "One of: status, play, pause, stop, volume, play_url.",
            },
        },
        "optional": {
            "host": {"type": "string", "description": "Receiver IPv4. Default: this dongle."},
            "value": {"type": "number", "description": "Volume 0.0-1.0 for the volume action."},
            "url": {"type": "string", "description": "Media URL for play_url."},
            "mime": {"type": "string", "description": "MIME type for play_url. Default video/mp4."},
            "stream": {"type": "string", "description": "BUFFERED (VOD, default) or LIVE."},
        },
    },
}


def run_tv(tv_control, command: str, params: dict) -> dict:
    from musegadget.executor import error, ok

    if tv_control is None:
        return error("tv commands need the Android bridge")
    try:
        if command == "tv.launch":
            return run_launch(tv_control, params)
        if command == "tv.cast":
            return run_cast(tv_control, params)
        handled = run_tv_control(tv_control, command, params)
        if handled is not None:
            return handled
    except Exception as exc:
        return error(f"{type(exc).__name__}: {exc}")
    return error(f"unsupported command: {command}")


def _bridge_ok(result) -> bool:
    return bool(result.getOk())


def _bridge_message(result) -> str:
    return str(result.getMessage())


def run_launch(tv_control, params: dict) -> dict:
    from musegadget.executor import error, ok

    target = params.get("target")
    if not isinstance(target, str) or not target.strip():
        return error("target is required")
    result = tv_control.launch(target.strip())
    if _bridge_ok(result):
        return ok({"status": "dispatched", "result": _bridge_message(result)})
    return error(_bridge_message(result))


def _is_started(state: dict) -> bool:
    """True once the receiver reports a real player state.

    BUFFERING counts as started (the load was accepted); UNKNOWN/IDLE
    with no title means the load died or never landed.
    """
    return state.get("player") in ("PLAYING", "PAUSED", "BUFFERING")


def _await_media_state(media_controller, tries: int = 4, gap_s: float = 2.0) -> dict:
    """Poll media status until the receiver reports a real player state.

    Returns the last seen ``{"player": ..., "title": ...}``.
    """
    import time

    state = {"player": None, "title": None}
    for _ in range(tries):
        try:
            status = media_controller.status
        except Exception:
            break
        state = {
            "player": getattr(status, "player_state", None),
            "title": getattr(status, "title", None),
        }
        if _is_started(state):
            break
        time.sleep(gap_s)
    return state


def _await_condition(predicate, tries=16, gap_s=0.25):
    import time
    for _ in range(tries):
        if predicate():
            return True
        time.sleep(gap_s)
    return False


def run_cast(tv_control, params: dict) -> dict:
    from musegadget.executor import error, ok

    try:
        import pychromecast
    except ImportError:
        return error("PyChromecast is not installed in this build; reinstall the APK")

    action = params.get("action")
    if action not in ("status", "play", "pause", "stop", "volume", "play_url"):
        return error(f"unknown cast action: {action!r}")

    host = params.get("host")
    if not host:
        ip = tv_control.deviceIp()
        if not _bridge_ok(ip):
            return error(f"no target host: {_bridge_message(ip)}")
        host = _bridge_message(ip)
    import uuid

    cast = None
    try:
        try:
            cast = pychromecast.get_chromecast_from_host(
                (host, 8009, uuid.uuid4(), None, None)
            )
            cast.wait(timeout=10)
        except Exception as exc:
            return error(f"unreachable Cast receiver at {host}: {exc}")
        if action == "status":
            cast.wait(timeout=5)
            status = cast.status
            media = cast.media_controller.status if cast.media_controller else None
            return ok({
                "host": host,
                "volume": round(status.volume_level, 2),
                "muted": status.volume_muted,
                "app": status.display_name,
                "player": getattr(media, "player_state", None),
                "title": getattr(media, "title", None),
            })
        if action in ("play", "pause", "stop"):
            if hasattr(cast.media_controller, "block_until_active"):
                cast.media_controller.block_until_active(timeout=5)
            expected = {"play": "PLAYING", "pause": "PAUSED", "stop": "IDLE"}[action]
            getattr(cast.media_controller, action)()
            if not _await_condition(lambda: getattr(cast.media_controller.status, "player_state", None) == expected):
                return error(f"receiver did not confirm {action}")
            return ok({"host": host, "action": action, "player": expected, "verified": True})
        if action == "volume":
            import math
            try:
                level = float(params.get("value"))
            except (TypeError, ValueError):
                return error("volume needs value 0.0-1.0")
            if not math.isfinite(level):
                return error("volume must be finite")
            level = max(0.0, min(1.0, level))
            cast.set_volume(level)
            if not _await_condition(lambda: abs(cast.status.volume_level - level) < 0.02):
                return error("receiver did not confirm volume")
            return ok({"host": host, "volume": round(cast.status.volume_level, 2), "verified": True})
        url = params.get("url")
        if not isinstance(url, str) or not url:
            return error("play_url needs url")
        from androidtv.integrations import http_url
        http_url(url)
        # pychromecast defaults streamType to LIVE; a VOD file loaded as
        # LIVE never leaves IDLE. Default to BUFFERED, allow LIVE.
        stream = (params.get("stream") or "BUFFERED").upper()
        if stream not in ("BUFFERED", "LIVE"):
            return error(f"unknown stream type: {stream!r} (want BUFFERED or LIVE)")
        mime = params.get("mime") or "video/mp4"
        # A LOAD into a lingering session plays without taking the
        # foreground (invisible playback). Quit first so every play_url
        # starts a fresh, visible receiver session; a quit failure just
        # means nothing was running.
        try:
            cast.quit_app()
        except Exception:
            pass
        cast.media_controller.play_media(url, mime, stream_type=stream)
        # play_media is fire-and-forget: a rejected load (cleartext http,
        # dead URL) still returns without raising. Worse, pychromecast
        # sends LOAD as soon as the launch is ACKed, while the receiver
        # web app is still booting — that LOAD is silently dropped and the
        # receiver sits at IDLE. Poll for a real player state; if the
        # first LOAD raced boot, send it once more at a ready receiver.
        state = _await_media_state(cast.media_controller)
        if not _is_started(state):
            cast.media_controller.play_media(url, mime, stream_type=stream)
            state = _await_media_state(cast.media_controller)
        if not _is_started(state):
            return error(f"receiver did not start playback (player={state['player']})")
        content = getattr(cast.media_controller.status, "content_id", None)
        if content is not None and content != url:
            return error("receiver reports a different media item")
        return ok({"host": host, "url": url, "status": "playing" if state["player"] == "PLAYING" else "accepted", **state})
    finally:
        if cast is not None:
            try:
                cast.disconnect(timeout=5)
            except Exception:
                pass


# ---- TV control fork additions -------------------------------------------
# Native commands delegate to DeviceBridge.invoke (Kotlin TvRemote) and keep
# its honest status semantics: confirmed / dispatched / needs_grant /
# unsupported. Destructive actions require confirm=true here, before any
# native call, so a stray model command cannot sleep the TV or rewrite
# settings.

def _spec(description, required=None, optional=None, timeout=30000):
    return {"description": description, "required": required or {},
            "optional": optional or {}, "timeout_ms": timeout}


def _f(kind, description):
    return {"type": kind, "description": description}


TV_COMMAND_SPECS.update({
    "tv.volume": _spec(
        "System volume: get/set 0-100/up/down/mute/unmute with readback.",
        {"action": _f("string", "get, set, up, down, mute, unmute.")},
        {"level": _f("integer", "0..100 for set."), "steps": _f("integer", "1..20 for up/down.")}),
    "tv.power": _spec(
        "Power status, sleep (confirm=true, accessibility grant), wake from light sleep. "
        "Power-on from cold standby is not possible from an app on the TV.",
        {"action": _f("string", "status, sleep, wake.")},
        {"confirm": _f("boolean", "Required true for sleep.")}),
    "tv.sleep_timer": _spec(
        "Sleep timer: set minutes / cancel / status.",
        {"action": _f("string", "set, cancel, status.")},
        {"minutes": _f("integer", "1..720 for set.")}),
    "tv.key": _spec(
        "Remote key via accessibility: back, home, recents, dpad_up/down/left/right/center, "
        "menu, search, notifications, quick_settings, media_play_pause/play/pause/next/prev/stop, "
        "volume_up/down, mute.",
        {"key": _f("string", "Key name.")},
        {"repeat": _f("integer", "1..30, default 1.")}),
    "tv.text": _spec(
        "Type text into the focused editable field (accessibility grant).",
        {"text": _f("string", "1..2000 chars.")},
        {"submit": _f("boolean", "Press IME enter after typing.")}),
    "tv.foreground": _spec(
        "Which app is in front (accessibility or usage-access grant)."),
    "tv.launch_verified": _spec(
        "Launch app/URL then poll foreground to confirm it appeared.",
        {"target": _f("string", "Package name or HTTP(S) URL.")},
        {"wait_ms": _f("integer", "Poll budget 500..15000, default 6000.")}, timeout=30000),
    "tv.bluetooth": _spec(
        "Bluetooth: list bonded, adapter state, connect/disconnect (best-effort hidden API, "
        "often unsupported on stock), open Bluetooth settings.",
        {"action": _f("string", "list, adapter, connect, disconnect, settings.")},
        {"address": _f("string", "MAC address for connect/disconnect."),
         "confirm": _f("boolean", "Required true for disconnect.")}),
    "tv.settings": _spec(
        "Allowlisted settings: grants report; get/set brightness, brightness_mode, "
        "screen_timeout_ms (write-settings grant); read screensaver keys.",
        {"action": _f("string", "grants, get, set.")},
        {"key": _f("string", "Allowlisted key."), "value": _f("integer", "Value for set."),
         "confirm": _f("boolean", "Required true for set.")}),
    "tv.media_session": _spec(
        "Control the playing app's media session: status/play/pause/play_pause/next/prev/stop/seek "
        "(notification-access grant).",
        {"action": _f("string", "status, play, pause, play_pause, next, prev, stop, seek.")},
        {"position_ms": _f("integer", "Seek target.")}),
    "tv.app_close": _spec(
        "Best-effort close a background app (confirm=true). Foreground apps survive.",
        {"package": _f("string", "Package name."), "confirm": _f("boolean", "Must be true.")}),
    "tv.search": _spec(
        "Global search for a query on the TV.",
        {"query": _f("string", "Search text.")}),
    "tv.netflix": _spec(
        "Open a Netflix title by numeric title id (deep link), optionally tap a profile name after.",
        {"title_id": _f("string", "Numeric Netflix title id.")},
        {"profile": _f("string", "Profile name to tap if the picker appears.")}, timeout=30000),
    "tv.youtube": _spec(
        "Open a YouTube video by id or a search query.",
        {}, {"video_id": _f("string", "YouTube video id."),
             "query": _f("string", "Search query instead of video_id.")}),
    "tv.inputs": _spec("List TV inputs; action=switch + label/input_id attempts HDMI passthrough (dispatched, TCL may ignore).",
        {}, {"action": _f("string", "list or switch."),
             "label": _f("string", "e.g. HDMI1."),
             "input_id": _f("string", "Exact TvInput id.")}),
    "tv.record": _spec("Screen record via MediaProjection: start opens consent prompt on TV, stop/status. DRM/HDMI records black.",
        {"action": _f("string", "start, stop, status.")}),
    "tv.display": _spec("Display resolution, refresh rate, HDR types."),
    "tv.audio_route": _spec(
        "Audio outputs list; set communication device by id (API 31+).",
        {"action": _f("string", "get or set.")},
        {"device_id": _f("integer", "Output device id for set.")}),
    "tv.health": _spec("Storage, network, Wi-Fi signal, screen state."),
    "tv.wol": _spec(
        "Send a Wake-on-LAN magic packet to another device on the LAN.",
        {"mac": _f("string", "MAC address.")},
        {"broadcast": _f("string", "Broadcast IPv4, default 255.255.255.255.")}),
    "tv.timer": _spec(
        "Kitchen timer: set minutes with label (card + speech + event at fire), cancel, status.",
        {"action": _f("string", "set, cancel, status.")},
        {"minutes": _f("integer", "1..1440."), "label": _f("string", "Timer label.")}),
    "tv.notifications": _spec(
        "Recent notifications (notification-access grant, in-memory only).",
        {}, {"limit": _f("integer", "1..30, default 10.")}),
    "tv.screenshot": _spec(
        "Screenshot as base64 JPEG (accessibility grant, API 30+; DRM video may be black).",
        {}, {}, timeout=30000),
    "tv.tap_text": _spec(
        "Tap the first on-screen element containing text (profile pickers).",
        {"label": _f("string", "Visible text to tap.")}),
    "tv.find_remote": _spec(
        "Beep-and-show card to find the TV/remote area (speech + card)."),
    "tv.ambient": _spec(
        "Ambient dashboard card (clock/status) for a while.",
        {}, {"minutes": _f("integer", "1..240, default 30."),
         "pip": _f("boolean", "Also show call avatar in corner (needs live call + overlay).")}),
    "tv.update_check": _spec(
        "Check the fork's GitHub releases for a newer APK. Never auto-installs."),
    "tv.wake": _spec(
        "Wake phrase: get/set phrase, sensitivity (low/default/high = cutoffs "
        "0.26/0.22/0.13) + opt-in enabled. 'Hey Muse' uses the true SDK detector "
        "bundled in the APK; a custom phrase needs a trained model in the slot "
        "(docs/WAKE-PHRASE.md). Status reports detector, listening, last trigger, "
        "scores and trigger count. Always-listening only with on-TV opt-in.",
        {"action": _f("string", "get or set.")},
        {"phrase": _f("string", "Wake phrase, e.g. 'Hey Westin Junior'."),
         "sensitivity": _f("string", "low, default or high."),
         "enabled": _f("boolean", "Opt-in always-listening.")}),
    "voice.call": _spec(
        "Realtime voice/video call with Muse: start/stop/status. Mic source auto/remote/"
        "builtin/bluetooth/usb; video=true adds the H.264 avatar when libopus is available. "
        "Wake word: true Hey Muse detector via tv.wake.",
        {"action": _f("string", "start, stop, status, inputs, pip.")},
        {"video": _f("boolean", "Avatar video, default true."),
         "mic_source": _f("string", "auto, remote, builtin, bluetooth, usb."),
         "full_duplex": _f("boolean", "Default false (half-duplex, less echo)."),
         "idle_timeout_s": _f("integer", "Silence hangup, default 60."),
         "pip": _f("boolean", "Corner PiP avatar (start) / enabled (action=pip)."),
         "enabled": _f("boolean", "For action=pip.")}, timeout=60000),
})

_NATIVE_TV = {
    "tv.volume", "tv.power", "tv.sleep_timer", "tv.key", "tv.text",
    "tv.foreground", "tv.bluetooth", "tv.settings", "tv.media_session",
    "tv.app_close", "tv.search", "tv.inputs", "tv.display", "tv.audio_route",
    "tv.health", "tv.wol", "tv.timer", "tv.notifications", "tv.screenshot",
    "tv.tap_text", "tv.wake", "tv.record",
}

_CONFIRM_RULES = {
    ("tv.power", "sleep"), ("tv.settings", "set"),
    ("tv.bluetooth", "disconnect"),
}


def _native(tv_control, command, params):
    import json
    from musegadget.executor import error, ok
    raw = tv_control.invoke(command, json.dumps(params))
    reply = json.loads(str(raw))
    if reply.get("ok"):
        return ok(reply.get("payload") or {})
    return error(reply.get("error") or "native command failed")


def _needs_confirm(command, params) -> bool:
    if command == "tv.app_close":
        return params.get("confirm") is not True
    return (command, params.get("action")) in _CONFIRM_RULES and params.get("confirm") is not True


def run_tv_control(tv_control, command: str, params: dict):
    """Dispatch for fork-added commands; returns None if not ours."""
    import time
    from musegadget.executor import error, ok

    if command in _NATIVE_TV:
        if _needs_confirm(command, params):
            return error(f"{command} {params.get('action', '')} requires confirm=true")
        return _native(tv_control, command, params)
    if command == "tv.launch_verified":
        target = params.get("target")
        if not isinstance(target, str) or not target.strip():
            return error("target is required")
        launched = run_launch(tv_control, {"target": target.strip()})
        if not launched.get("ok"):
            return launched
        wait_ms = params.get("wait_ms", 6000)
        if isinstance(wait_ms, bool) or not isinstance(wait_ms, int) or not 500 <= wait_ms <= 15000:
            return error("wait_ms must be 500..15000")
        deadline = time.monotonic() + wait_ms / 1000
        foreground = None
        while time.monotonic() < deadline:
            reply = _native(tv_control, "tv.foreground", {})
            if reply.get("ok"):
                foreground = reply["payload"]
                if target.strip() == foreground.get("package"):
                    return ok({"status": "confirmed", "target": target.strip(),
                               "foreground": foreground})
            else:
                return ok({"status": "dispatched", "target": target.strip(),
                           "foreground_check": reply.get("error")})
            time.sleep(0.4)
        return ok({"status": "dispatched", "target": target.strip(),
                   "foreground": foreground,
                   "note": "launched but foreground not confirmed in time"})
    if command == "tv.netflix":
        title_id = str(params.get("title_id") or "")
        if not title_id.isdigit():
            return error("title_id must be the numeric Netflix title id")
        url = f"https://www.netflix.com/title/{title_id}?source=30"
        launched = run_launch(tv_control, {"target": url})
        if not launched.get("ok"):
            return launched
        profile = params.get("profile")
        tapped = None
        if isinstance(profile, str) and profile.strip():
            time.sleep(2.5)
            reply = _native(tv_control, "tv.tap_text", {"label": profile.strip()})
            tapped = reply.get("payload") if reply.get("ok") else {"status": "error",
                                                                    "error": reply.get("error")}
        return ok({"status": "dispatched", "url": url, "profile_tap": tapped,
                   "note": "Netflix may show the profile picker first; playback is not confirmed"})
    if command == "tv.youtube":
        video_id = params.get("video_id")
        query = params.get("query")
        if isinstance(video_id, str) and video_id.strip():
            if not all(c.isalnum() or c in "-_" for c in video_id.strip()):
                return error("video_id has invalid characters")
            url = f"https://www.youtube.com/watch?v={video_id.strip()}"
        elif isinstance(query, str) and query.strip():
            from urllib.parse import quote_plus
            url = f"https://www.youtube.com/results?search_query={quote_plus(query.strip())}"
        else:
            return error("video_id or query is required")
        launched = run_launch(tv_control, {"target": url})
        if not launched.get("ok"):
            return launched
        return ok({"status": "dispatched", "url": url})
    if command == "tv.find_remote":
        _native(tv_control, "screen.show", {
            "title": "Here!", "text": "Your TV is over here.", "ttl_s": 60})
        _native(tv_control, "speech.say", {"text": "Here I am. The remote is probably nearby."})
        return ok({"status": "dispatched", "note": "card + speech on the TV"})
    if command == "tv.ambient":
        minutes = params.get("minutes", 30)
        if isinstance(minutes, bool) or not isinstance(minutes, int) or not 1 <= minutes <= 240:
            return error("minutes must be 1..240")
        import datetime
        now = datetime.datetime.now().strftime("%I:%M %p").lstrip("0")
        if params.get("pip"):
            try:
                tv_control.callPip(True)
            except Exception:
                pass
        reply = _native(tv_control, "screen.show", {
            "title": now, "text": "Muse is here. Ask for anything.",
            "ttl_s": minutes * 60})
        if not reply.get("ok"):
            return reply
        return ok({"status": "dispatched", "minutes": minutes})
    if command == "tv.update_check":
        return _update_check()
    if command == "voice.call":
        from androidtv.voicecall import run_voice_call
        return run_voice_call(tv_control, params)
    return None


_UPDATE_REPO = "CryptoCode14/muse-gadget-everywhere"


def _update_check():
    import json
    import urllib.request
    from musegadget.executor import error, ok
    url = f"https://api.github.com/repos/{_UPDATE_REPO}/releases/latest"
    request = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json",
                                                   "User-Agent": "muse-gadget-everywhere"})
    try:
        with urllib.request.urlopen(request, timeout=15) as response:
            data = json.loads(response.read().decode("utf-8"))
    except Exception as exc:
        return error(f"update check failed: {type(exc).__name__}")
    assets = [{"name": a.get("name"), "url": a.get("browser_download_url"),
               "size": a.get("size")} for a in data.get("assets", [])]
    return ok({"status": "confirmed", "latest_tag": data.get("tag_name"),
               "published_at": data.get("published_at"), "assets": assets,
               "note": "install manually via Downloader; never auto-installed"})

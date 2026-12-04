"""RatDesk 原生桌面控制端的局部 stdio 适配层。

仅由用户主动连接已保存的设备。复用 ratdesk.Cli / DesktopSession 和原协议；
没有旧 GUI、网络监听、自动执行命令或凭据日志。关闭宿主管道销毁会话。
"""
import base64
import contextlib
import json
import os
import re
import socket
import ssl
import sys
import time
import zlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import ratdesk as core

MAX_REQUEST = 1024 * 1024
MAX_RESPONSE = 64 * 1024 * 1024
MAX_PIXELS = 16 * 1024 * 1024


class SessionError(Exception):
    def __init__(self, code, detail="", **fields):
        super().__init__(code)
        self.code, self.detail, self.fields = code, detail, fields


def text(req, key, limit=4000, optional=False):
    value = req.get(key, "" if optional else None)
    if not isinstance(value, str) or len(value) > limit or "\0" in value or (not optional and not value):
        raise SessionError("invalid")
    return value


def integer(req, key, lo, hi):
    n = req.get(key)
    if type(n) is not int or not lo <= n <= hi:
        raise SessionError("invalid")
    return n


def result(**fields):
    return {"ok": True, **fields}


def safe_detail(value):
    return str(value).replace("\0", "")[:1000]


def saved_devices():
    return core._hostbook_read(core.HOSTS_PATH)[0]


def saved_device(ident):
    for item in saved_devices():
        if item["name"] == ident:
            return item
    raise SessionError("missing")


def fixture_target(host):
    # A native self-test cannot reach any device outside loopback.
    if os.environ.get("RATDESK_SESSION_TEST_LOOPBACK") == "1" and host not in ("127.0.0.1", "localhost"):
        raise SessionError("invalid")


def transport_for(item, relay_password=""):
    if item.get("mode") == "relay":
        relay = str(item.get("relay") or "")
        fixture_target(core._parse_relay(relay)[0])
        if relay_password:
            relay_host, relay_port, _ = core._parse_relay(relay)
            if ":" in relay_password:
                raise SessionError("invalid")
            relay = "%s:%d:%s" % (relay_host, relay_port, relay_password)
        return core.RelayTransport(relay, item["ident"])
    host = str(item.get("host") or "")
    fixture_target(host)
    return core.DirectTransport(host, int(item.get("port") or core.DEFAULT_PORT))


def pin_reader(label):
    try:
        with open(core.KNOWN_HOSTS, encoding="utf-8") as f:
            known = json.load(f)
        if not isinstance(known, dict):
            raise ValueError("invalid store")
        return known.get(label)
    except FileNotFoundError:
        return None
    except (OSError, ValueError):
        raise SessionError("trust_store")


def remote_basename(path):
    # The remote platform may differ; never let a remote name escape the picked local folder.
    name = path.replace("\\", "/").rstrip("/").rsplit("/", 1)[-1]
    if not name or name in (".", "..") or any(c in name for c in ':*?"<>|/\\') or name.rstrip(" .") != name:
        raise SessionError("invalid")
    if os.name == "nt" and re.fullmatch(r"(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\..*)?", name, re.IGNORECASE):
        raise SessionError("invalid")
    return name


class UiSession:
    def __init__(self, emit_progress=None):
        self.emit_progress = emit_progress
        self.cli = None
        self.active_id = None
        self.caps = {}
        self.desktop = None
        self.frame_gen = -1
        self.frame_size = None
        self.last_screen = None
        self.password_saved = None
        self._original_pin = core.pin_fingerprint

    def close_desktop(self):
        if self.desktop is not None:
            self.desktop.release_all()
            self.desktop.close()
        self.desktop = None
        self.frame_gen = -1
        self.frame_size = None

    def close(self):
        self.close_desktop()
        if self.cli is not None:
            self.cli.close()
        self.cli, self.active_id, self.caps, self.last_screen = None, None, {}, None
        self.password_saved = None
        core.pin_fingerprint = self._original_pin

    def state(self):
        return {"activeId": self.active_id, "caps": self.caps,
                "cwd": self.cli.cwd_srv if self.cli else None,
                "version": self.cli.app_ver if self.cli else None,
                "passwordSaved": self.password_saved}

    def remember_password(self, item, password):
        # Keep the legacy DPAPI format, never accept its plaintext fallback.
        if os.name != "nt":
            return False
        encrypted = core._dpapi_encrypt(password)
        if not encrypted.startswith("dpapi:"):
            return False
        handle, first = core._acquire_single_instance()
        try:
            if not first or not handle:
                return False
            items, _ = core._hostbook_read(core.HOSTS_PATH)
            for record in items:
                if record == item:
                    record["password"] = encrypted
                    core._hostbook_write(core.HOSTS_PATH, items)
                    return True
            return False
        except (OSError, core.HostBookError, ValueError):
            return False
        finally:
            core._release_ui_instance(handle)

    def connect(self, req):
        if self.cli is not None:
            raise SessionError("busy")
        ident = text(req, "id", 64)
        item = saved_device(ident)
        password = text(req, "password", 128, True) or core._dpapi_decrypt(item.get("password", ""))
        if not password:
            raise SessionError("password_required")
        expected = text(req, "fingerprint", 64, True)
        if expected and not re.fullmatch("[0-9a-f]{64}", expected):
            raise SessionError("invalid")
        transport = transport_for(item, text(req, "relayPassword", 128, True))
        recorded = pin_reader(transport.label)
        new_pin = [None]

        def checked_pin(label, fp, trust):
            if recorded:
                if recorded != fp:
                    raise SessionError("fingerprint_changed")
            elif expected != fp:
                raise SessionError("trust_required", fingerprint=fp)
            else:
                new_pin[0] = fp

        core.pin_fingerprint = checked_pin
        try:
            cli = core.Cli(transport, password, True)
            self.cli, self.active_id = cli, ident
            if new_pin[0]:
                # Persist only after mutual HMAC authentication, and never replace a known pin.
                if pin_reader(transport.label) not in (None, new_pin[0]):
                    raise SessionError("fingerprint_changed")
                self._original_pin(transport.label, new_pin[0], True)
            core.pin_fingerprint = self._original_pin
            cli.tls.settimeout(20)
            try:
                self.caps = cli.call("info").get("caps") or {}
            except core.RemoteError:
                self.caps = {}
            if req.get("remember") is True:
                self.password_saved = self.remember_password(item, password)
            return result(state=self.state())
        except Exception:
            self.close()
            raise

    def client(self):
        if self.cli is None:
            raise SessionError("not_connected")
        return self.cli

    def probe(self):
        items = saved_devices()[:200]

        def one(item):
            if item["name"] == self.active_id:
                return item["name"], True
            if item.get("mode") == "relay":
                try:
                    fixture_target(core._parse_relay(item.get("relay") or "")[0])
                    return item["name"], core.host_probe(item, timeout=1.0)
                except (SessionError,ValueError):
                    return item["name"], None
            host = str(item.get("host") or "")
            try:
                fixture_target(host)
                with socket.create_connection((host, int(item.get("port") or core.DEFAULT_PORT)), timeout=1.0):
                    return item["name"], True
            except (OSError, SessionError, ValueError):
                return item["name"], False

        with ThreadPoolExecutor(max_workers=8) as pool:
            return result(online=dict(pool.map(one, items)))

    def files(self, req):
        c = self.client()
        if req.get("path"):
            c.call("cd", path=text(req, "path"))
        r = c.call("ls", path=".")
        return result(cwd=r.get("cwd") or c.cwd_srv, entries=r["entries"])

    def transfer(self, req):
        c = self.client()
        local = text(req, "local", 32767)
        op = req["op"]
        paths = req.get("paths")
        if not isinstance(paths, list) or not 1 <= len(paths) <= 64:
            raise SessionError("invalid")
        if any(not isinstance(p, str) or not p or len(p) > 32767 or "\0" in p for p in paths):
            raise SessionError("invalid")
        def callback(index):
            if self.emit_progress is None:
                return None
            def progress(done,total,speed):
                self.emit_progress({"index":index+1,"count":len(paths),"done":done,"total":total,"speed":speed})
            return progress
        if op == "upload":
            for index,source in enumerate(paths):
                if not Path(source).exists():
                    raise SessionError("local_missing")
                c.put(source, remote_basename(source), streams=0, prog_cb=callback(index))
        else:
            dest = Path(local)
            if not dest.is_dir():
                raise SessionError("local_missing")
            for index,source in enumerate(paths):
                target = dest / remote_basename(source)
                if target.is_symlink():
                    raise SessionError("invalid")
                c.get(source, str(target), streams=0, prog_cb=callback(index))
        return result(count=len(paths))

    def frame(self):
        d = self.desktop
        if not d:
            raise SessionError("not_connected")
        if d.closed:
            detail = d.err or "stream closed"
            self.close_desktop()
            raise SessionError("desktop_closed", safe_detail(detail))
        payload = None
        with d.lock:
            if d.buf is not None and d.gen != self.frame_gen:
                w, h = d.w, d.h
                if w <= 0 or h <= 0 or w * h > MAX_PIXELS:
                    raise SessionError("frame_too_large")
                dirty = d.dirty
                if (w, h) != self.frame_size or self.frame_gen < 0 or not dirty:
                    x, y, rw, rh = 0, 0, w, h
                else:
                    x = max(0, min(r[0] for r in dirty))
                    y = max(0, min(r[1] for r in dirty))
                    right = min(w, max(r[0] + r[2] for r in dirty))
                    bottom = min(h, max(r[1] + r[3] for r in dirty))
                    rw, rh = right - x, bottom - y
                if rw <= 0 or rh <= 0:
                    raise SessionError("invalid")
                raw = b"".join(bytes(d.buf[row * d.stride + x * 4:row * d.stride + (x + rw) * 4])
                               for row in range(y, y + rh))
                d.dirty = []
                self.frame_gen = d.gen
                self.frame_size = (w, h)
                payload = (w, h, x, y, rw, rh, raw)
            clip, d.remote_clip = d.remote_clip, None
        frame = None
        if payload:
            w, h, x, y, rw, rh, raw = payload
            encoded = base64.b64encode(zlib.compress(raw, 1)).decode("ascii")
            if len(encoded) > MAX_RESPONSE - 1024:
                raise SessionError("frame_too_large")
            frame = {"width": w, "height": h, "x": x, "y": y, "w": rw, "h": rh, "pixels": encoded}
        return result(frame=frame, rtt=d.rtt_ms, jitter=d.jitter_ms, paused=bool(d.paused),
                      cursor=d.cursor_shape, clip=clip, scale=d.scale)

    def desktop_control(self, req):
        d = self.desktop
        if not d or d.closed:
            raise SessionError("desktop_closed")
        action = text(req, "action", 20)
        if action == "quality":
            q = text(req, "quality", 10)
            if q not in core.QUALITY_PRESETS:
                raise SessionError("invalid")
            d.set_quality(q)
        elif action == "view":
            if type(req.get("viewOnly")) is not bool:
                raise SessionError("invalid")
            d.set_view_only(req["viewOnly"])
        elif action == "monitor":
            d.set_monitor(integer(req, "index", 0, max(0, len(d.monitors) - 1)))
        elif action == "resync":
            d.resync()
            self.frame_gen = -1
        elif action == "clip_sync":
            if type(req.get("enabled")) is not bool:
                raise SessionError("invalid")
            d.set_clip_sync(req["enabled"])
        elif action == "release":
            d.release_all()
        else:
            raise SessionError("invalid")
        return result()

    def input(self, req):
        d = self.desktop
        if not d or d.closed:
            raise SessionError("desktop_closed")
        events = req.get("events")
        if not isinstance(events, list) or len(events) > 128:
            raise SessionError("invalid")
        for event in events:
            if not isinstance(event, dict):
                raise SessionError("invalid")
            op = event.get("op")
            if op == "release":
                d.release_all()
                continue
            if d.view_only:
                continue
            if op == "mm":
                m = {"op": op, "x": integer(event, "x", 0, max(0, d.w - 1)),
                     "y": integer(event, "y", 0, max(0, d.h - 1))}
            elif op in ("md", "mu"):
                m = {"op": op, "btn": integer(event, "btn", 1, 5)}
            elif op in ("kd", "ku"):
                m = {"op": op, "vk": integer(event, "vk", 1, 255)}
            elif op in ("wh", "whh"):
                m = {"op": op, "d": integer(event, "d", -120, 120)}
            else:
                raise SessionError("invalid")
            d.input(m)
        return result()

    def dispatch(self, req):
        if not isinstance(req, dict):
            raise SessionError("invalid")
        op = req.get("op")
        if op == "connect":
            return self.connect(req)
        if op == "disconnect":
            self.close()
            return result(state=self.state())
        if op == "status":
            if self.cli and not self.desktop:
                if self.cli.ping_ms() is None:
                    self.close()
            return result(state=self.state())
        if op == "probe":
            return self.probe()
        if op == "wake":
            if os.environ.get("RATDESK_SESSION_TEST_LOOPBACK") == "1":
                raise SessionError("invalid")
            mac = text(req, "mac", 32)
            if not re.fullmatch(r"(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}", mac):
                raise SessionError("invalid")
            core.wake_wol(mac)
            return result()
        c = self.client()
        if op == "files":
            return self.files(req)
        if op == "mkdir":
            name = text(req, "path")
            if remote_basename(name) != name:
                raise SessionError("invalid")
            c.call("mkdir", path=name)
            return result()
        if op == "delete":
            paths = req.get("paths")
            if not isinstance(paths, list) or not 1 <= len(paths) <= 64:
                raise SessionError("invalid")
            for path in paths:
                # Reject broad empty/root/current/parent deletes; UI requests explicit selected entries.
                if not isinstance(path, str) or len(path) > 4000 or not path or "\0" in path or remote_basename(path) != path:
                    raise SessionError("invalid")
            for path in paths:
                c.call("del", path=path)
            return result(count=len(paths))
        if op in ("upload", "download"):
            return self.transfer(req)
        if op == "terminal":
            command = text(req, "command", 16000)
            if command.strip().lower() == "pwd":
                return result(out=c.cwd_srv+"\n",err="",code=0,elapsed=0)
            if command.strip().lower().startswith("cd "):
                folder=command.strip()[3:].strip()
                if len(folder)>=2 and folder[0]==folder[-1] and folder[0] in ("'",'"'):
                    folder=folder[1:-1]
                c.call("cd",path=folder)
                return result(out=c.cwd_srv+"\n",err="",code=0,elapsed=0)
            if req.get("path"):
                c.call("cd", path=text(req, "path"))
            with c.ctl_lock:
                c.tls.settimeout(75)
                try:
                    r = c.call("exec", cmd=command, timeout=60)
                finally:
                    c.tls.settimeout(20)
            return result(out=r.get("out", ""), err=r.get("err", ""), code=r.get("code"), elapsed=r.get("elapsed"))
        if op == "info":
            return result(info=c.call("info"))
        if op == "speed":
            mb = integer(req, "mb", 1, 512)
            down, up = c.speedtest(mb)
            return result(down=down, up=up)
        if op == "clip_get":
            return result(text=c.call("clip_get")["text"])
        if op == "clip_set":
            c.call("clip_set", text=text(req, "text", MAX_REQUEST - 1024, True))
            return result()
        if op == "screen":
            png = c.call("screen")["png"]
            if not isinstance(png, str) or len(png) > MAX_RESPONSE - 1024:
                raise SessionError("frame_too_large")
            data = base64.b64decode(png, validate=True)
            if not data.startswith(b"\x89PNG\r\n\x1a\n"):
                raise SessionError("invalid")
            self.last_screen = data
            return result(png=png)
        if op == "save_screen":
            if self.last_screen is None:
                raise SessionError("invalid")
            path = Path(text(req, "local", 32767))
            path.write_bytes(self.last_screen)
            return result()
        if op == "desktop_start":
            self.close_desktop()
            q = text(req, "quality", 10, True) or "auto"
            if q not in core.QUALITY_PRESETS:
                raise SessionError("invalid")
            d = core.DesktopSession(c, quality=q, clip_sync=False)
            self.desktop = d
            d.set_view_only(True)
            return result(monitors=d.monitors, quality=d.quality)
        if op == "desktop_stop":
            self.close_desktop()
            return result()
        if op == "desktop_frame":
            return self.frame()
        if op == "desktop_control":
            return self.desktop_control(req)
        if op == "desktop_input":
            return self.input(req)
        raise SessionError("invalid")


def main():
    import threading
    wire = sys.stdout
    output_lock = threading.Lock()
    def emit(value):
        encoded = json.dumps(value, ensure_ascii=True, separators=(",", ":"))
        if len(encoded) > MAX_RESPONSE:
            encoded = '{"ok":false,"error":"response_too_large"}'
        with output_lock:
            print(encoded, file=wire, flush=True)
    session = UiSession(lambda progress: emit({"progress":progress}))
    try:
        with contextlib.redirect_stdout(sys.stderr):
            while True:
                line = sys.stdin.buffer.readline(MAX_REQUEST + 1)
                if not line:
                    break
                if len(line) > MAX_REQUEST:
                    break
                try:
                    req = json.loads(line)
                    response = session.dispatch(req)
                except SessionError as exc:
                    response = {"ok": False, "error": exc.code, "detail": exc.detail, **exc.fields}
                except core.HostBookError as exc:
                    response = {"ok": False, "error": exc.code}
                except core.RemoteError as exc:
                    detail = safe_detail(exc)
                    code = "auth_failed" if "密码错误" in detail else "version_mismatch" if "协议版本" in detail else "remote_error"
                    response = {"ok": False, "error": code, "detail": detail}
                except (socket.timeout, ConnectionError, ssl.SSLError, OSError):
                    session.close()
                    response = {"ok": False, "error": "connection_lost"}
                except (KeyError, TypeError, ValueError, RuntimeError):
                    response = {"ok": False, "error": "invalid"}
                emit(response)
    finally:
        session.close()


if __name__ == "__main__":
    main()

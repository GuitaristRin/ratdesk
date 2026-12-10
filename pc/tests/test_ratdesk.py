import hashlib
import ipaddress
import json
import os
import queue
import secrets
import socket
import ssl
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

_PC_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
if _PC_DIR not in sys.path:
    sys.path.insert(0, _PC_DIR)

import ratdesk  # noqa: E402
import ui_session  # noqa: E402


def _make_local_pair():
    """在 Windows 与 POSIX 上通用的回环连接对，避免依赖 Unix-only socketpair。"""
    lsn = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    lsn.bind(("127.0.0.1", 0))
    lsn.listen(1)
    port = lsn.getsockname()[1]
    c = socket.create_connection(("127.0.0.1", port), timeout=5)
    s, _ = lsn.accept()
    lsn.close()
    c.settimeout(5)
    s.settimeout(5)
    return c, s


class TestProtocolAndHelpers(unittest.TestCase):

    def test_wire_send_recv_roundtrip_and_limits(self):
        c, s = _make_local_pair()
        try:
            payload = {"op": "ls", "path": "C:\\Users\\测试\\文档", "quote": "\"hi\"\nline2"}
            ratdesk.send_msg(c, payload)
            got = ratdesk.recv_msg(s)
            self.assertEqual(got, payload)
            ratdesk._tune_desktop_sock(c)
            # 超过长度限制拒绝
            s.sendall((100 * 1024 * 1024).to_bytes(4, "big"))
            with self.assertRaises(ValueError):
                ratdesk.recv_msg(c)
        finally:
            c.close()
            s.close()

        c2, s2 = _make_local_pair()
        try:
            s2.close()
            with self.assertRaises(ConnectionError):
                ratdesk.recv_exact(c2, 4)
        finally:
            c2.close()

    def test_safe_join_blocks_traversal_and_drive(self):
        with tempfile.TemporaryDirectory() as tmp:
            ok = ratdesk._safe_join(tmp, "sub/a.txt", tmp)
            self.assertTrue(os.path.abspath(ok).startswith(os.path.abspath(tmp)))
            for bad in ("../escape.txt", "a/../../escape.txt", "C:evil.txt", "a/b:c/d", ""):
                with self.assertRaises(PermissionError):
                    ratdesk._safe_join(tmp, bad, tmp)

    def test_changed_rects_static_partial_and_full(self):
        sw, sh = 128, 128
        a = bytearray(sw * sh * 4)
        b = bytearray(sw * sh * 4)
        self.assertEqual(ratdesk._changed_rects(a, b, sw, sh, T=64), [])
        a[0] = 255
        self.assertEqual(ratdesk._changed_rects(a, b, sw, sh, T=64), [(0, 0, 64, 64)])
        for i in range(len(a)):
            a[i] = 1
        self.assertEqual(ratdesk._changed_rects(a, b, sw, sh, T=64), [(0, 0, 128, 128)])

    def test_relay_parsing_and_hmac(self):
        self.assertEqual(ratdesk._parse_relay("vps.example.com:47780:pw"), ("vps.example.com", 47780, "pw"))
        self.assertEqual(ratdesk._parse_relay("vps.example.com"), ("vps.example.com", ratdesk.DEFAULT_RELAY_PORT, None))
        tok = ratdesk._relay_auth("pw1", "client", "s1", "ABCDEF")
        self.assertEqual(len(tok), 64)
        self.assertTrue(ratdesk._relay_auth_ok("pw1", {"role": "client", "session": "s1", "id": "ABCDEF", "auth": tok}))
        self.assertFalse(ratdesk._relay_auth_ok("wrong", {"role": "client", "session": "s1", "id": "ABCDEF", "auth": tok}))
        self.assertTrue(ratdesk._relay_auth_ok(None, {"role": "ping"}))

    def test_misc_helpers_encoding_and_graphics(self):
        self.assertEqual(ratdesk.human_size(0), "0 B")
        self.assertIn("KB", ratdesk.human_size(2048))
        self.assertIn("MB", ratdesk.human_size(5 * 1024 * 1024))
        self.assertIn("GB", ratdesk.human_size(2 * 1024 ** 3))
        self.assertIn("TB", ratdesk.human_size(3 * 1024 ** 4))

        self.assertEqual(ratdesk._decode_out("你好".encode("utf-8")), "你好")
        self.assertEqual(ratdesk._decode_out("测试".encode("gbk")), "测试")
        self.assertTrue(isinstance(ratdesk.locale_pref(), str))
        self.assertTrue(isinstance(ratdesk.lan_ips(), list))
        self.assertTrue(isinstance(ratdesk._default_local_ip(), str))
        self.assertTrue(len(ratdesk._ps_encoded("echo hi")) > 0)
        self.assertEqual(ratdesk.split_ranges(0, 4), [[0, 0]])
        self.assertEqual(ratdesk.auto_streams(1024), 1)
        self.assertEqual(ratdesk.auto_streams(20 * 1024 * 1024), 2)
        self.assertEqual(ratdesk.auto_streams(100 * 1024 * 1024), 4)
        self.assertEqual(len(ratdesk._pattern_buf()), ratdesk.CHUNK)
        self.assertEqual(len(ratdesk._balance_groups([("a", "a", 10), ("b", "b", 5), ("c", "c", 1)], 2)), 2)

        with mock.patch.dict(os.environ, {"RATDESK_PASSWORD": "env-pw"}):
            self.assertEqual(ratdesk._env_password(), "env-pw")
        self.assertEqual(ratdesk._split('put "a b.txt" \'c d.txt\''), ["put", "a b.txt", "c d.txt"])
        self.assertEqual(ratdesk._split('unclosed "quote'), ["unclosed", '"quote'])

        self.assertGreater(ratdesk._qpc_sec(), 0.0)
        ev = threading.Event()
        self.assertFalse(ratdesk._wait_wake(ev, 0))
        self.assertFalse(ratdesk._wait_wake(ev, 0.005))
        ev.set()
        self.assertTrue(ratdesk._wait_wake(ev, 0.05))
        self.assertTrue(ratdesk._wait_wake(ev, 0.5))

        lsn = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            lsn.bind(("127.0.0.1", 0))
            lsn.listen(1)
            p = lsn.getsockname()[1]
            self.assertTrue(ratdesk._port_listening(p, "127.0.0.1"))
        finally:
            lsn.close()
        self.assertFalse(ratdesk._port_listening(p, "127.0.0.1"))

        class _Ev:
            def __init__(self, keycode=0, keysym="", char=""):
                self.keycode = keycode
                self.keysym = keysym
                self.char = char

        self.assertEqual(ratdesk._vk_of_event(_Ev(0, "Return", "\r")), 0x0D)
        self.assertEqual(ratdesk._vk_of_event(_Ev(0, "a", "a")), ord("A"))
        self.assertEqual(ratdesk._vk_of_event(_Ev(0, "Unknown", "")), None)
        if os.name == "nt":
            self.assertEqual(ratdesk._vk_of_event(_Ev(65, "a", "a")), 65)

        with tempfile.TemporaryDirectory() as tmp:
            log_file = os.path.join(tmp, "srv.log")
            with mock.patch.object(ratdesk, "LOG_PATH", log_file), \
                    mock.patch.object(ratdesk, "DATA_DIR", tmp):
                ratdesk._log("log-line")
                ratdesk._vlog("vlog-line")
            self.assertTrue(os.path.isfile(log_file))
            self.assertTrue(os.path.isfile(os.path.join(tmp, "view.log")))

            old_dir = os.path.join(tmp, ".lanlink")
            new_dir = os.path.join(tmp, ".ratdesk")
            os.makedirs(old_dir)
            with open(os.path.join(old_dir, "k.txt"), "w", encoding="utf-8") as f:
                f.write("ok")
            with mock.patch("os.path.expanduser", return_value=tmp), \
                    mock.patch.object(ratdesk, "DATA_DIR", new_dir):
                ratdesk._migrate_legacy_dir()
            self.assertTrue(os.path.isfile(os.path.join(new_dir, "k.txt")))

        # PNG / RGBA / 矢量图标 / ICO
        self.assertTrue(ratdesk._png_image(bytes([255, 0, 0] * 16), 4, 4).startswith(b"\x89PNG\r\n\x1a\n"))
        self.assertTrue(ratdesk._png_image4(bytes([0, 255, 0, 255] * 16), 4, 4).startswith(b"\x89PNG\r\n\x1a\n"))
        s_rgb, s_sz = ratdesk._mouse_rgb(16)
        self.assertEqual((len(s_rgb), s_sz), (16 * 16 * 3, 16))
        b_rgb, b_sz = ratdesk._mouse_rgb(48)
        self.assertEqual((len(b_rgb), b_sz), (48 * 48 * 3, 48))
        self.assertTrue(ratdesk._mouse_png(24).startswith(b"\x89PNG\r\n\x1a\n"))
        self.assertEqual(ratdesk._ico_bytes((16, 32))[:6], b"\x00\x00\x01\x00\x02\x00")

        # _extract_rect / _blit_rect / _send_frame / _send_jpeg_frame
        sw, sh = 16, 16
        stride = sw * 4
        src = bytearray((i * 13) & 0xFF for i in range(sw * sh * 4))
        rect = (2, 2, 6, 4)
        raw = ratdesk._extract_rect(src, stride, *rect)
        dst = bytearray(sw * sh * 4)
        ratdesk._blit_rect(dst, stride, *rect, raw, 0)
        self.assertEqual(ratdesk._extract_rect(dst, stride, *rect), raw)

        c, s = _make_local_pair()
        try:
            # 1) 小帧随机不可压缩数据直发
            rnd_raw = os.urandom(64 * 64 * 4)
            sent_b, _ = ratdesk._send_frame(c, 64, 64, 1, [(0, 0, 64, 64)], rnd_raw, True, 1)
            self.assertGreater(sent_b, len(rnd_raw))
            hdr = ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
            self.assertEqual(hdr[0], 2)
            blk = ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
            self.assertEqual(blk[8:], rnd_raw)

            # 2) JPEG 帧发送
            fake_jpg = b"\xff\xd8\xff\xe0TESTJPG\xff\xd9"
            jsent, _ = ratdesk._send_jpeg_frame(c, 64, 64, 1, (0, 0, 64, 64), fake_jpg, True)
            self.assertGreater(jsent, len(fake_jpg))
            jhdr = ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
            self.assertEqual(jhdr[5] & 2, 2)
            jblk = ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
            self.assertEqual(jblk[8:], fake_jpg)

            # 3) 大帧多块并发压缩
            big_raw = (b"\x11\x22\x33\x00" * (256 * 256)) + os.urandom(64 * 1024)
            with mock.patch.object(ratdesk, "_DESKTOP_SYNC_MAX", 32 * 1024), \
                    mock.patch.object(ratdesk, "_DESKTOP_CHUNK", 64 * 1024):
                got_nch = []

                def drain():
                    h2 = ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
                    nch = int.from_bytes(h2[17:21], "big")
                    for _ in range(nch):
                        ratdesk.recv_exact(s, int.from_bytes(ratdesk.recv_exact(s, 4), "big"))
                    got_nch.append(nch)

                th = threading.Thread(target=drain, daemon=True)
                th.start()
                n_sent, _ = ratdesk._send_frame(c, 256, 256, 1, [(0, 0, 256, 256)], big_raw, True, 1)
                th.join(timeout=5.0)
                self.assertGreater(n_sent, 0)
                self.assertGreater(got_nch[0], 1)
        finally:
            c.close()
            s.close()

    def test_tokens_auth_lock_desk_hoststore_progress_upnp_and_wol(self):
        toks = ratdesk.Tokens()
        t1 = toks.new(mode="put", path="/tmp/a")
        self.assertEqual(toks.pop(t1)["path"], "/tmp/a")
        self.assertIsNone(toks.pop("missing-tok"))
        t_exp = toks.new(mode="get", path="/tmp/b")
        toks.d[t_exp]["expires"] = time.time() - 10
        self.assertIsNone(toks.pop(t_exp))
        t_fresh = toks.new(mode="get", path="/tmp/c")
        self.assertNotIn(t_exp, toks.d)
        self.assertIsNotNone(toks.pop(t_fresh))

        with ratdesk.AUTH_FAILS_LOCK:
            ratdesk.AUTH_FAILS.clear()
        ip = "198.51.100.9"
        self.assertTrue(ratdesk._auth_check_ip(ip))
        for _ in range(ratdesk.AUTH_FAIL_MAX):
            ratdesk._auth_fail(ip)
        self.assertFalse(ratdesk._auth_check_ip(ip))
        with ratdesk.AUTH_FAILS_LOCK:
            ratdesk.AUTH_FAILS.clear()

        with ratdesk._DESK_STREAMS["lock"]:
            ratdesk._DESK_STREAMS["n"] = 0
        try:
            self.assertTrue(ratdesk._desk_acquire())
            self.assertTrue(ratdesk._desk_acquire())
            self.assertTrue(ratdesk._desk_acquire())
            self.assertFalse(ratdesk._desk_acquire())
        finally:
            for _ in range(4):
                ratdesk._desk_release()

        # HostStore + DPAPI
        self.assertEqual(ratdesk._dpapi_encrypt(""), "")
        self.assertEqual(ratdesk._dpapi_decrypt(""), "")
        self.assertEqual(ratdesk._dpapi_decrypt("plain"), "plain")
        with tempfile.TemporaryDirectory() as tmp:
            hf = os.path.join(tmp, "hosts.json")
            with mock.patch.object(ratdesk, "DATA_DIR", tmp), \
                    mock.patch.object(ratdesk, "HOSTS_PATH", hf):
                enc = ratdesk._dpapi_encrypt("MySecret!123")
                self.assertEqual(ratdesk._dpapi_decrypt(enc), "MySecret!123")
                st = ratdesk.HostStore()
                st.upsert({"name": "A", "mode": "direct", "host": "10.0.0.1", "port": 47777, "password": enc})
                st.upsert({"name": "A", "mode": "direct", "host": "10.0.0.2", "port": 47778, "password": enc})
                st.remove("A")
                self.assertEqual(st.items, [])

        # Progress 回调与 TTY 渲染
        updates = []
        p1 = ratdesk.Progress(100, "↑", cb=lambda d, t, sp: updates.append((d, t)))
        p1.add(40)
        p1.last = time.time() - 1.0
        self.assertIsNotNone(p1._speed(0.5))
        p1.add(60)
        p1.finish(True)
        self.assertEqual(updates[-1], (100, 100))

        tty_ticks = {"n": 0}
        p2_ref = [None]
        rendered = threading.Event()

        def fast_tick(_s):
            tty_ticks["n"] += 1
            if tty_ticks["n"] >= 2 and p2_ref[0] is not None:
                p2_ref[0].stop = True
                rendered.set()

        with mock.patch("sys.stdout.isatty", return_value=True), \
                mock.patch("time.sleep", side_effect=fast_tick):
            p2 = ratdesk.Progress(100, "↓")
            p2_ref[0] = p2
            p2.last = time.time() - 1.0
            p2.add(50)
            rendered.wait(timeout=2.0)
            p2.finish(True)
        p3 = ratdesk.Progress(100, "↑")
        p3.add(10)
        p3.finish(False)

        # UPnP XML & SOAP + WoL
        xml = (
            "<root><device><serviceList>"
            "<service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>"
            "<controlURL>/ctl/IPConn</controlURL></service>"
            "</serviceList></device></root>"
        ).encode("utf-8")

        class _Resp:
            def __init__(self, data):
                self._data = data

            def read(self):
                return self._data

            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

        with mock.patch("urllib.request.urlopen", return_value=_Resp(xml)):
            self.assertEqual(
                ratdesk._upnp_services("http://192.168.1.1:5000/desc.xml"),
                [("urn:schemas-upnp-org:service:WANIPConnection:1", "http://192.168.1.1:5000/ctl/IPConn")],
            )
        with mock.patch("urllib.request.urlopen", side_effect=OSError("unreachable")):
            self.assertEqual(ratdesk._upnp_services("http://192.168.1.1:5000/desc.xml"), [])
        with mock.patch("urllib.request.urlopen", return_value=_Resp(b"<ok/>")):
            self.assertEqual(ratdesk._upnp_soap("http://192.168.1.1:5000/ctl", "urn:svc", "AddPortMapping", "<a/>"), b"<ok/>")

        with self.assertRaises(ValueError):
            ratdesk.wake_wol("INVALID-MAC")
        sent_pkts = []

        class _FakeUdp:
            def setsockopt(self, *a):
                pass

            def sendto(self, pkt, target):
                sent_pkts.append((pkt, target))

            def close(self):
                pass

        with mock.patch("socket.socket", return_value=_FakeUdp()):
            ratdesk.wake_wol("AA-BB-CC-DD-EE-FF")
        self.assertEqual(sent_pkts[0][0], b"\xff" * 6 + bytes.fromhex("AABBCCDDEEFF") * 16)

    def test_ui_session_helper_validation_branches(self):
        """补齐 pc/ui_session.py 的参数校验、信任库、路径清洗与 probe 边缘分支。"""
        with self.assertRaises(ui_session.SessionError):
            ui_session.text({"a": 123}, "a")
        with self.assertRaises(ui_session.SessionError):
            ui_session.text({"a": "bad\0nul"}, "a")
        with self.assertRaises(ui_session.SessionError):
            ui_session.integer({"n": True}, "n", 0, 10)
        with self.assertRaises(ui_session.SessionError):
            ui_session.integer({"n": 99}, "n", 0, 10)
        self.assertEqual(ui_session.safe_detail("a\0b"), "ab")

        with mock.patch.dict(os.environ, {"RATDESK_SESSION_TEST_LOOPBACK": "1"}):
            with self.assertRaises(ui_session.SessionError):
                ui_session.fixture_target("10.0.0.1")
            ui_session.fixture_target("127.0.0.1")

        with self.assertRaises(ui_session.SessionError):
            ui_session.transport_for({"mode": "relay", "relay": "127.0.0.1:47780", "ident": "ABC"}, "bad:pw")
        with self.assertRaises(ui_session.SessionError):
            ui_session.remote_basename("..")
        with self.assertRaises(ui_session.SessionError):
            ui_session.remote_basename(".")
        with self.assertRaises(ui_session.SessionError):
            ui_session.remote_basename("bad:name")
        if os.name == "nt":
            with self.assertRaises(ui_session.SessionError):
                ui_session.remote_basename("CON.txt")
        self.assertEqual(ui_session.remote_basename("/dir/file.txt"), "file.txt")

        with tempfile.TemporaryDirectory() as tmp:
            kh = os.path.join(tmp, "known_hosts.json")
            hf = os.path.join(tmp, "hosts.json")
            with mock.patch.object(ratdesk, "KNOWN_HOSTS", kh), \
                    mock.patch.object(ratdesk, "HOSTS_PATH", hf):
                self.assertIsNone(ui_session.pin_reader("lbl"))
                with open(kh, "w", encoding="utf-8") as f:
                    f.write("[]")
                with self.assertRaises(ui_session.SessionError):
                    ui_session.pin_reader("lbl")
                with open(hf, "w", encoding="utf-8") as f:
                    json.dump([{"name": "d1", "mode": "direct", "host": "127.0.0.1", "port": 1}], f)
                sess = ui_session.UiSession()
                try:
                    with self.assertRaises(ui_session.SessionError):
                        sess.client()
                    with self.assertRaises(ui_session.SessionError):
                        sess.connect({"id": "missing"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.connect({"id": "d1"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.connect({"id": "d1", "password": "pw", "fingerprint": "bad-fp"})
                    pr = sess.probe()
                    self.assertTrue(pr["ok"])
                    self.assertIn("d1", pr["online"])

                    # dispatch / desktop_control / input / frame / transfer 边缘分支
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch("not-a-dict")
                    with self.assertRaises(ui_session.SessionError):
                        sess.frame()
                    with self.assertRaises(ui_session.SessionError):
                        sess.desktop_control({"action": "resync"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.input({"events": []})
                    with mock.patch.dict(os.environ, {"RATDESK_SESSION_TEST_LOOPBACK": "1"}):
                        with self.assertRaises(ui_session.SessionError):
                            sess.dispatch({"op": "wake", "mac": "AA:BB:CC:DD:EE:FF"})
                    with mock.patch.dict(os.environ, {"RATDESK_SESSION_TEST_LOOPBACK": "0"}):
                        with self.assertRaises(ui_session.SessionError):
                            sess.dispatch({"op": "wake", "mac": "bad-mac"})
                        with mock.patch.object(ratdesk, "wake_wol"):
                            self.assertTrue(sess.dispatch({"op": "wake", "mac": "AA:BB:CC:DD:EE:FF"})["ok"])

                    class _FakeDesk:
                        def __init__(self):
                            self.lock = threading.Lock()
                            self.closed = False
                            self.err = ""
                            self.w = 8
                            self.h = 8
                            self.stride = 32
                            self.buf = bytearray(8 * 8 * 4)
                            self.gen = 1
                            self.dirty = [(0, 0, 4, 4)]
                            self.remote_clip = "clip"
                            self.rtt_ms = 2.0
                            self.jitter_ms = 0.5
                            self.paused = False
                            self.cursor_shape = "arrow"
                            self.scale = 1.0
                            self.monitors = [{"id": 0}]
                            self.view_only = False
                            self.quality = "auto"
                            self.calls = []
                        def set_quality(self, q): self.calls.append(("q", q))
                        def set_view_only(self, v): self.view_only = v; self.calls.append(("v", v))
                        def set_monitor(self, i): self.calls.append(("m", i))
                        def resync(self): self.calls.append(("resync",))
                        def set_clip_sync(self, e): self.calls.append(("cs", e))
                        def release_all(self): self.calls.append(("rel",))
                        def input(self, m): self.calls.append(("in", m))
                        def close(self): self.closed = True

                    class _FakeCli:
                        def __init__(self):
                            self.cwd_srv = "/srv"
                            self.ctl_lock = threading.Lock()
                            self.tls = mock.Mock()
                            self.calls = []
                        def ping_ms(self): return None
                        def call(self, op, **kw):
                            self.calls.append((op, kw))
                            if op == "screen":
                                return {"png": "bm90LXBuZw=="}
                            return {"ok": True, "out": "o", "err": "", "code": 0, "elapsed": 0}
                        def close(self): pass

                    sess.cli = _FakeCli()
                    sess.desktop = _FakeDesk()
                    # frame + dirty + closed
                    fr = sess.frame()
                    self.assertTrue(fr["ok"])
                    self.assertIsNotNone(fr["frame"])
                    sess.desktop.gen = 2
                    sess.desktop.dirty = [(0, 0, 4, 4)]
                    fr2 = sess.frame()
                    self.assertEqual(fr2["frame"]["w"], 4)
                    # desktop_control 全部 action 与非法分支
                    self.assertTrue(sess.desktop_control({"action": "quality", "quality": "fluent"})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.desktop_control({"action": "quality", "quality": "nope"})
                    self.assertTrue(sess.desktop_control({"action": "view", "viewOnly": False})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.desktop_control({"action": "view", "viewOnly": "no"})
                    self.assertTrue(sess.desktop_control({"action": "monitor", "index": 0})["ok"])
                    self.assertTrue(sess.desktop_control({"action": "resync"})["ok"])
                    self.assertTrue(sess.desktop_control({"action": "clip_sync", "enabled": True})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.desktop_control({"action": "clip_sync", "enabled": 1})
                    self.assertTrue(sess.desktop_control({"action": "release"})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.desktop_control({"action": "bogus"})
                    # input 全部事件类型与非法分支
                    self.assertTrue(sess.input({"events": [
                        {"op": "mm", "x": 1, "y": 2},
                        {"op": "md", "btn": 1},
                        {"op": "mu", "btn": 1},
                        {"op": "kd", "vk": 65},
                        {"op": "ku", "vk": 65},
                        {"op": "wh", "d": 1},
                        {"op": "whh", "d": -1},
                        {"op": "release"},
                    ]})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.input({"events": "bad"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.input({"events": ["bad"]})
                    with self.assertRaises(ui_session.SessionError):
                        sess.input({"events": [{"op": "unknown"}]})
                    # closed desktop -> frame raises desktop_closed
                    sess.desktop.closed = True
                    sess.desktop.err = "closed-by-test"
                    with self.assertRaises(ui_session.SessionError):
                        sess.frame()
                    # terminal pwd/cd/path, screen invalid PNG, save_screen, mkdir/delete/transfer invalid, unknown op
                    self.assertEqual(sess.dispatch({"op": "terminal", "command": "pwd"})["out"], "/srv\n")
                    self.assertEqual(sess.dispatch({"op": "terminal", "command": 'cd "sub"'})["out"], "/srv\n")
                    self.assertTrue(sess.dispatch({"op": "terminal", "command": "echo 1", "path": "/srv"})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "screen"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "save_screen", "local": os.path.join(tmp, "s.png")})
                    sess.last_screen = b"\x89PNG\r\n\x1a\n"
                    out_png = os.path.join(tmp, "s.png")
                    self.assertTrue(sess.dispatch({"op": "save_screen", "local": out_png})["ok"])
                    self.assertTrue(os.path.exists(out_png))
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "mkdir", "path": "a/b"})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "delete", "paths": []})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "upload", "paths": []})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "upload", "paths": [os.path.join(tmp, "no_such_file")]})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "download", "paths": ["a.txt"], "local": os.path.join(tmp, "no_dir")})
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "desktop_start", "quality": "invalid"})
                    self.assertTrue(sess.dispatch({"op": "desktop_stop"})["ok"])
                    with self.assertRaises(ui_session.SessionError):
                        sess.dispatch({"op": "unknown_op"})
                    # status ping_ms()==None 自动关闭
                    st = sess.dispatch({"op": "status"})
                    self.assertIsNone(st["state"]["activeId"])
                finally:
                    sess.close()


class _IsolatedServerBase(unittest.TestCase):

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.data_dir = os.path.join(self._tmp.name, "data")
        self.root_dir = os.path.join(self._tmp.name, "root")
        self.work_dir = os.path.join(self._tmp.name, "work")
        os.makedirs(self.data_dir, exist_ok=True)
        os.makedirs(self.root_dir, exist_ok=True)
        os.makedirs(self.work_dir, exist_ok=True)
        self._patches = [
            mock.patch.object(ratdesk, "DATA_DIR", self.data_dir),
            mock.patch.object(ratdesk, "KNOWN_HOSTS", os.path.join(self.data_dir, "known_hosts.json")),
            mock.patch.object(ratdesk, "HOSTS_PATH", os.path.join(self.data_dir, "hosts.json")),
            mock.patch.object(ratdesk, "MENU_CFG_PATH", os.path.join(self.data_dir, "menu.json")),
        ]
        for p in self._patches:
            p.start()
        with ratdesk.AUTH_FAILS_LOCK:
            ratdesk.AUTH_FAILS.clear()
        self._stops = []
        self._threads = []

    def tearDown(self):
        for ev in self._stops:
            ev.set()
        for th in self._threads:
            th.join(timeout=5.0)
        with ratdesk.AUTH_FAILS_LOCK:
            ratdesk.AUTH_FAILS.clear()
        ratdesk.ALLOW_NETS = []
        ratdesk.SERVER_RO = False
        ratdesk.SERVER_NO_EXEC = False
        for p in reversed(self._patches):
            p.stop()
        self._tmp.cleanup()

    def start_server(self, password="TestPass#2026", root=None, relay=None,
                     allow=None, no_exec=False, read_only=False):
        stop_ev = threading.Event()
        ready_ev = threading.Event()
        info = {}

        def _on_ready(port, ident, ips):
            info.update({"port": port, "ident": ident, "ips": ips})
            ready_ev.set()

        th = threading.Thread(
            target=ratdesk.serve,
            kwargs=dict(
                listen="127.0.0.1", port=0, password=password,
                root=(root if root is not None else self.root_dir),
                relay=relay, upnp=False, allow=allow,
                no_exec=no_exec, read_only=read_only,
                stop_event=stop_ev, on_ready=_on_ready,
            ),
            daemon=True,
        )
        self._stops.append(stop_ev)
        self._threads.append(th)
        th.start()
        self.assertTrue(ready_ev.wait(timeout=15.0), "被控端启动超时")
        return info, stop_ev

    def start_relay(self, password="relay:pw"):
        stop_ev = threading.Event()
        ready_ev = threading.Event()
        info = {}

        def _on_ready(port):
            info["port"] = port
            ready_ev.set()

        th = threading.Thread(
            target=ratdesk.relay_server,
            kwargs=dict(
                listen="127.0.0.1", port=0, password=password,
                stop_event=stop_ev, on_ready=_on_ready,
            ),
            daemon=True,
        )
        self._stops.append(stop_ev)
        self._threads.append(th)
        th.start()
        self.assertTrue(ready_ev.wait(timeout=10.0), "中继启动超时")
        return info, stop_ev


class TestServerClientRelayAndDesktop(_IsolatedServerBase):

    def test_tofu_pin_auth_allowlist_and_readonly_noexec(self):
        # 1) 白名单拦截（测试后立即复位 ALLOW_NETS）
        srv_allow, stop_allow = self.start_server(allow=["10.255.255.254"])
        try:
            with self.assertRaises((ratdesk.RemoteError, ConnectionError, OSError)):
                ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv_allow["port"]), "TestPass#2026", trust=True)
        finally:
            stop_allow.set()
            ratdesk.ALLOW_NETS = []

        # 2) pin_fingerprint 交互确认（拒绝/EOF/接受/损坏 known_hosts/指纹篡改拦截）
        with mock.patch("builtins.input", return_value="n"):
            with self.assertRaises(ratdesk.RemoteError):
                ratdesk.pin_fingerprint("h1:1", "ab" * 32, trust=False)
        with mock.patch("builtins.input", side_effect=EOFError):
            with self.assertRaises(ratdesk.RemoteError):
                ratdesk.pin_fingerprint("h2:1", "ab" * 32, trust=False)
        with mock.patch("builtins.input", return_value="y"):
            ratdesk.pin_fingerprint("h3:1", "ab" * 32, trust=False)
        with open(ratdesk.KNOWN_HOSTS, "w", encoding="utf-8") as f:
            f.write("{corrupt")
        ratdesk.pin_fingerprint("h4:1", "cd" * 32, trust=True)
        with self.assertRaises(ratdesk.RemoteError):
            ratdesk.pin_fingerprint("h4:1", "ef" * 32, trust=True)

        # 3) 只读模式与 --no-exec 模式拦截（v1.18.2 --read-only 禁用 put/mkdir/del）
        srv_ro, stop_ro = self.start_server(read_only=True)
        cli_ro = ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv_ro["port"]), "TestPass#2026", trust=True)
        try:
            self.assertTrue(cli_ro.call("info")["ok"])
            self.assertIsNotNone(cli_ro.ping_ms())
            for op, kw in (
                ("put_file", {"path": "x.txt", "size": 1}),
                ("mkdir", {"path": "sub"}),
                ("del", {"path": "x.txt"}),
            ):
                with self.assertRaises(ratdesk.RemoteError):
                    cli_ro.call(op, **kw)
        finally:
            cli_ro.close()
            stop_ro.set()
            ratdesk.SERVER_RO = False

        srv_ne, _ = self.start_server(no_exec=True)
        cli_ne = ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv_ne["port"]), "TestPass#2026", trust=True)
        try:
            with self.assertRaises(ratdesk.RemoteError):
                cli_ne.call("exec", cmd="echo hi")
            with self.assertRaises(ratdesk.RemoteError):
                cli_ne.call("desktop_begin", quality="auto")
            cli_ne.call("mkdir", path="ok_dir")
            self.assertTrue(os.path.isdir(os.path.join(self.root_dir, "ok_dir")))
        finally:
            cli_ne.close()

        # 错误密码与版本不匹配
        with self.assertRaises(ratdesk.RemoteError):
            ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv_ne["port"]), "WrongPass", trust=True)
        raw_v = ratdesk.DirectTransport("127.0.0.1", srv_ne["port"]).open(trust=True)
        try:
            ratdesk.send_msg(raw_v, {"op": "auth1", "nc": "00" * 16, "ver": 999, "app": "bad"})
            self.assertFalse(ratdesk.recv_msg(raw_v)["ok"])
        finally:
            raw_v.close()

    def test_server_ops_files_resume_speedtest_reopen_and_repl(self):
        srv, _ = self.start_server()
        cli = ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv["port"]), "TestPass#2026", trust=True)
        try:
            # 正常及错误分支
            cli.call("mkdir", path="d1/sub")
            self.assertTrue(cli.call("cd", path="d1")["cwd"].endswith("d1"))
            self.assertTrue(cli.call("pwd")["cwd"].endswith("d1"))
            self.assertTrue(cli.call("ping")["ok"])
            self.assertIsNotNone(cli.ping_ms())
            for op, kw in (
                ("cd", {"path": "no_such"}),
                ("ls", {"path": "no_such"}),
                ("stat", {"path": "no_such"}),
                ("del", {"path": "no_such"}),
                ("get_file", {"path": "sub"}),
                ("get_begin", {"path": "no_such"}),
                ("put_batch_end", {"token": "bad-tok"}),
                ("unknown_op", {}),
            ):
                with self.assertRaises(ratdesk.RemoteError):
                    cli.call(op, **kw)

            # 单文件上传下载（含 0 字节、断点续传、大文件多流与断线重试）
            local_f = os.path.join(self.work_dir, "hello.bin")
            raw_data = os.urandom(128 * 1024 + 17)
            with open(local_f, "wb") as f:
                f.write(raw_data)
            cli.put(local_f, "hello.bin", streams=2)
            st = cli.call("stat", path="hello.bin")
            self.assertEqual(st["size"], len(raw_data))
            dl_f = os.path.join(self.work_dir, "dl_hello.bin")
            cli.get("hello.bin", dl_f, streams=2)
            with open(dl_f, "rb") as f:
                self.assertEqual(f.read(), raw_data)

            # 0 字节上传下载
            empty_f = os.path.join(self.work_dir, "empty.bin")
            with open(empty_f, "wb"):
                pass
            cli.put(empty_f, "empty.bin")
            empty_dl = os.path.join(self.work_dir, "empty_dl.bin")
            cli.get("empty.bin", empty_dl)
            self.assertEqual(os.path.getsize(empty_dl), 0)

            # 上传与下载断点续传（.lpart）
            res_data = b"0123456789ABCDEF" * 4096
            res_local = os.path.join(self.work_dir, "resume.bin")
            with open(res_local, "wb") as f:
                f.write(res_data)
            remote_res = os.path.join(self.root_dir, "d1", "resume.bin")
            with open(remote_res, "wb") as f:
                f.write(res_data[:32768] + b"\x00" * 32768)
            with open(remote_res + ".lpart", "w", encoding="utf-8") as f:
                json.dump({"size": len(res_data), "nstreams": 2, "done": [[0, 32768]]}, f)
            cli.put(res_local, "resume.bin", streams=2)
            with open(remote_res, "rb") as f:
                self.assertEqual(f.read(), res_data)

            dl_res = os.path.join(self.work_dir, "dl_resume.bin")
            with open(dl_res, "wb") as f:
                f.write(res_data[:32768] + b"\x00" * 32768)
            with open(dl_res + ".lpart", "w", encoding="utf-8") as f:
                json.dump({"size": len(res_data), "nstreams": 2, "done": [[0, 32768]]}, f)
            cli.get("resume.bin", dl_res, streams=2)
            with open(dl_res, "rb") as f:
                self.assertEqual(f.read(), res_data)

            # 混合目录（空目录 + 小文件批量 + >=8MB 大文件）双向传输
            up_dir = os.path.join(self.work_dir, "pkg")
            os.makedirs(os.path.join(up_dir, "empty_sub"), exist_ok=True)
            os.makedirs(os.path.join(up_dir, "inner"), exist_ok=True)
            for i in range(4):
                with open(os.path.join(up_dir, "inner", "f%d.txt" % i), "wb") as f:
                    f.write(("hello-%d" % i).encode("utf-8"))
            with open(os.path.join(up_dir, "big.bin"), "wb") as f:
                f.write(b"Z" * (8 * 1024 * 1024 + 512))

            cli.put(up_dir, "remote_pkg")
            dl_dir = os.path.join(self.work_dir, "dl_pkg")
            cli.get("remote_pkg", dl_dir)
            self.assertTrue(os.path.isdir(os.path.join(dl_dir, "empty_sub")))
            self.assertEqual(os.path.getsize(os.path.join(dl_dir, "big.bin")), 8 * 1024 * 1024 + 512)

            # 单文件上传下载首次断连自动重试并恢复
            orig_dc = cli._data_conn
            drop = {"n": 0}

            def flaky_once():
                drop["n"] += 1
                if drop["n"] == 1:
                    raise ConnectionError("transient")
                return orig_dc()

            retry_f = os.path.join(self.work_dir, "retry.bin")
            with open(retry_f, "wb") as f:
                f.write(b"RETRY" * 1024)
            with mock.patch.object(cli, "_data_conn", side_effect=flaky_once), \
                    mock.patch("time.sleep", lambda s: None):
                cli.put(retry_f, "retry.bin", streams=1)
            drop["n"] = 0
            retry_dl = os.path.join(self.work_dir, "retry_dl.bin")
            with mock.patch.object(cli, "_data_conn", side_effect=flaky_once), \
                    mock.patch("time.sleep", lambda s: None):
                cli.get("retry.bin", retry_dl, streams=1)
            self.assertEqual(os.path.getsize(retry_dl), 5120)

            # 不存在本地文件拒绝
            with self.assertRaises(ratdesk.RemoteError):
                cli.put(os.path.join(self.work_dir, "not_exist.bin"), "x.bin")

            # 无效数据令牌
            bad_s = cli._data_conn()
            try:
                ratdesk.send_msg(bad_s, {"token": "invalid-tok", "mode": "get"})
                with self.assertRaises((ConnectionError, OSError)):
                    ratdesk.recv_msg(bad_s)
            finally:
                bad_s.close()

            # speedtest + exec + reopen
            down, up = cli.speedtest(mb=1, conns=1)
            self.assertGreater(down, 0.0)
            self.assertGreater(up, 0.0)
            ex = cli.call("exec", cmd="python -c \"print('ok_ex')\"", timeout=15)
            self.assertEqual(ex["code"], 0)
            with mock.patch("subprocess.run", side_effect=ratdesk.subprocess.TimeoutExpired("c", 1, b"o", b"e")):
                self.assertEqual(cli.call("exec", cmd="x", timeout=1)["code"], -1)
            cli.reopen()
            self.assertTrue(cli.call("ping")["ok"])

            # screen / msg / clip_get / clip_set + REPL 全部命令
            fake_png = ratdesk._png_image(b"\x00\x00\x00" * 4, 2, 2)

            def write_fake_png(out_p):
                with open(out_p, "wb") as pf:
                    pf.write(fake_png)

            screen_out = os.path.join(self.work_dir, "repl_screen.png")
            dl_repl = os.path.join(self.work_dir, "repl_get.bin")
            with mock.patch.object(ratdesk, "_ps_screenshot", side_effect=write_fake_png), \
                    mock.patch.object(ratdesk, "_ps_msgbox", return_value=None), \
                    mock.patch.object(ratdesk, "clip_get_text", return_value="clip-repl", create=True), \
                    mock.patch.object(ratdesk, "clip_set_text", return_value=None, create=True), \
                    mock.patch.object(ratdesk, "wake_wol", return_value=None), \
                    mock.patch.object(ratdesk, "_confirm", side_effect=[False, True]):
                if os.name == "nt":
                    self.assertTrue(cli.call("screen")["ok"])
                    self.assertTrue(cli.call("msg", text="hi")["ok"])
                    self.assertEqual(cli.call("clip_get")["text"], "clip-repl")
                    self.assertTrue(cli.call("clip_set", text="v")["ok"])
                    # PowerShell 回退路径
                    fake_p = mock.Mock(stdout=b"ps-clip\r\n")
                    with mock.patch.object(ratdesk, "clip_get_text", return_value=None, create=True), \
                            mock.patch.object(ratdesk, "clip_set_text", side_effect=OSError("busy"), create=True), \
                            mock.patch("subprocess.run", return_value=fake_p):
                        self.assertEqual(cli.call("clip_get")["text"], "ps-clip")
                        self.assertTrue(cli.call("clip_set", text="v2")["ok"])
                else:
                    with mock.patch.object(ratdesk, "_X11_OK", False):
                        for op, kw in (("screen", {}), ("msg", {"text": "h"}), ("clip_get", {}), ("clip_set", {"text": "x"})):
                            with self.assertRaises(ratdesk.RemoteError):
                                cli.call(op, **kw)

                with open(os.path.join(self.root_dir, "empty.bin"), "wb"):
                    pass
                self.assertTrue(ratdesk.repl_once(cli, ""))
                self.assertTrue(ratdesk.repl_once(cli, "help"))
                self.assertTrue(ratdesk.repl_once(cli, "status"))
                self.assertTrue(ratdesk.repl_once(cli, "pwd"))
                self.assertTrue(ratdesk.repl_once(cli, "ls"))
                self.assertTrue(ratdesk.repl_once(cli, "cd ."))
                self.assertTrue(ratdesk.repl_once(cli, "stat empty.bin"))
                self.assertTrue(ratdesk.repl_once(cli, "info"))
                self.assertTrue(ratdesk.repl_once(cli, "mkdir repl_dir"))
                self.assertTrue(ratdesk.repl_once(cli, "get"))
                self.assertTrue(ratdesk.repl_once(cli, 'get empty.bin "%s"' % dl_repl))
                self.assertTrue(ratdesk.repl_once(cli, "put"))
                self.assertTrue(ratdesk.repl_once(cli, 'put "%s" repl_up.bin' % dl_repl))
                self.assertTrue(ratdesk.repl_once(cli, "exec"))
                self.assertTrue(ratdesk.repl_once(cli, "!python -c \"import sys; print('o'); print('e', file=sys.stderr)\""))
                self.assertTrue(ratdesk.repl_once(cli, "exec python -c \"print(1)\""))
                self.assertTrue(ratdesk.repl_once(cli, "speedtest 1"))
                self.assertTrue(ratdesk.repl_once(cli, "wake"))
                self.assertTrue(ratdesk.repl_once(cli, "wake AA-BB-CC-DD-EE-FF"))
                if os.name == "nt":
                    self.assertTrue(ratdesk.repl_once(cli, 'screen "%s"' % screen_out))
                    self.assertTrue(ratdesk.repl_once(cli, "msg"))
                    self.assertTrue(ratdesk.repl_once(cli, "msg hello"))
                    self.assertTrue(ratdesk.repl_once(cli, "clip"))
                    self.assertTrue(ratdesk.repl_once(cli, "clip newtext"))
                self.assertTrue(ratdesk.repl_once(cli, "del"))
                self.assertTrue(ratdesk.repl_once(cli, "del repl_up.bin"))
                self.assertTrue(ratdesk.repl_once(cli, "del repl_up.bin"))
                self.assertTrue(ratdesk.repl_once(cli, "unknown_cmd"))
                self.assertFalse(ratdesk.repl_once(cli, "quit"))
            cli.call("del", path="repl_dir")
        finally:
            cli.close()

    def test_relay_e2e_and_error_paths(self):
        rinfo, rstop = self.start_relay(password="rpw")
        rport = rinfo["port"]
        relay_addr = "127.0.0.1:%d:rpw" % rport
        srv, srv_stop = self.start_server(relay=relay_addr)
        ident = srv["ident"]

        deadline = time.monotonic() + 8.0
        online = False
        while time.monotonic() < deadline:
            if ratdesk.host_probe({"mode": "relay", "relay": relay_addr, "ident": ident}, timeout=1.0):
                online = True
                break
            time.sleep(0.05)  # test-stability: allow(polling-sleep) reason: 等待独立线程目标机完成回环中继注册握手，已有显式单调截止时间
        self.assertTrue(online)

        rt = ratdesk.RelayTransport(relay_addr, ident)
        cli = ratdesk.Cli(rt, "TestPass#2026", trust=True)
        try:
            self.assertTrue(cli.call("info")["ok"])
        finally:
            cli.close()

        # host_probe 直连与错误分支
        self.assertTrue(ratdesk.host_probe({"mode": "direct", "host": "127.0.0.1", "port": srv["port"]}, timeout=1.0))
        self.assertFalse(ratdesk.host_probe({"mode": "direct", "host": "", "port": 1}, timeout=0.5))
        self.assertFalse(ratdesk.host_probe({"mode": "relay", "relay": "", "ident": ""}, timeout=0.5))

        # 中继认证失败 / 缺 id / 未知 role / 目标离线
        for payload in (
            {"role": "ping", "id": "NOPE", "auth": "bad"},
            {"role": "target", "id": "", "auth": ratdesk._relay_auth("rpw", "target", "", "")},
            {"role": "dial", "session": "nosess", "auth": ratdesk._relay_auth("rpw", "dial", "nosess", "")},
            {"role": "bogus", "id": "NOPE", "auth": ratdesk._relay_auth("rpw", "bogus", "", "NOPE")},
            {"role": "client", "session": "s1", "id": "NOPE", "auth": ratdesk._relay_auth("rpw", "client", "s1", "NOPE")},
        ):
            sk = socket.create_connection(("127.0.0.1", rport), timeout=5)
            try:
                sk.sendall((json.dumps(payload) + "\n").encode("utf-8"))
                try:
                    self.assertFalse(json.loads(ratdesk._readline(sk)).get("ok"))
                except ConnectionError:
                    pass
            finally:
                sk.close()

        with self.assertRaises(ratdesk.RemoteError):
            ratdesk.RelayTransport("127.0.0.1:%d:wrong" % rport, "NOPE").open(trust=True)

        srv_stop.set()
        rstop.set()

    def test_desktop_stream_input_gamepad_and_desktop_session(self):
        """覆盖 desktop_stream_loop、desktop_input_loop（含手柄/相对鼠标/释放）与 DesktopSession（含异常帧与 JPEG）。"""
        srv, _ = self.start_server()
        monitors = [
            {"x": 0, "y": 0, "w": 16, "h": 16, "primary": True},
            {"x": 16, "y": 0, "w": 16, "h": 16, "primary": False},
        ]
        grab_n = {"n": 0}
        fa = bytearray(b"\xff\x00\x00\x00" * 256)
        fb = bytearray(b"\x00\x00\xff\x00" * 256)
        injected = []
        rel_done = threading.Event()

        class _FakeGrabber:
            def grab(self, scale, x, y, w, h):
                grab_n["n"] += 1
                n = grab_n["n"]
                if n == 1:
                    return fa, None, w, h, w, h
                if n == 2:
                    return fa, fa, w, h, w, h
                if n == 3:
                    return fb, fa, w, h, w, h
                if n in (4, 5, 6):
                    raise OSError("locked")
                return fb, fb, w, h, w, h

            def close(self):
                pass

        class _FakePads:
            def __init__(self, on_rumble=None):
                self._cb = on_rumble

            def add(self, slot, name):
                if self._cb:
                    self._cb(slot, 128, 64)
                return True, "vigem", "ok"

            def update(self, slot, *a):
                injected.append(("pad", slot))

            def remove(self, slot):
                injected.append(("pad_del", slot))

            def reset_all(self):
                injected.append(("pad_reset",))

            def close(self):
                pass

        cur_n = {"n": 0}

        def _fake_cursor_state():
            cur_n["n"] += 1
            return ("arrow", 1, 2, True) if cur_n["n"] == 1 else ("hand", 3, 4, True)

        cli = ratdesk.Cli(ratdesk.DirectTransport("127.0.0.1", srv["port"]), "TestPass#2026", trust=True)
        try:
            with mock.patch.object(ratdesk, "_DESKTOP_OK", True), \
                    mock.patch.object(ratdesk, "_Grabber", _FakeGrabber, create=True), \
                    mock.patch.object(ratdesk, "_GamepadSession", _FakePads, create=True), \
                    mock.patch.object(ratdesk, "_monitors_or_default", return_value=monitors, create=True), \
                    mock.patch.object(ratdesk, "_physical_desktop", return_value=(16, 16), create=True), \
                    mock.patch.object(ratdesk, "_capture_block_state", return_value=("locked", "锁屏"), create=True), \
                    mock.patch.object(ratdesk, "cursor_shape", side_effect=lambda: _fake_cursor_state()[0], create=True), \
                    mock.patch.object(ratdesk, "cursor_state", side_effect=_fake_cursor_state, create=True), \
                    mock.patch.object(ratdesk, "clip_get_text", return_value="srv-clip", create=True), \
                    mock.patch.object(ratdesk, "clip_set_text", return_value=None, create=True), \
                    mock.patch.object(ratdesk, "inject_move_abs", side_effect=lambda x, y: injected.append(("mm", x, y)), create=True), \
                    mock.patch.object(ratdesk, "inject_move_rel", side_effect=lambda dx, dy: (injected.append(("mr", dx, dy)), rel_done.set()), create=True), \
                    mock.patch.object(ratdesk, "inject_button", side_effect=lambda b, d: injected.append(("btn", b, d)), create=True), \
                    mock.patch.object(ratdesk, "inject_wheel", side_effect=lambda d: injected.append(("wh", d)), create=True), \
                    mock.patch.object(ratdesk, "inject_wheel_h", side_effect=lambda d: injected.append(("whh", d)), create=True), \
                    mock.patch.object(ratdesk, "inject_key", side_effect=lambda vk, up=False: injected.append(("key", vk, up)), create=True), \
                    mock.patch.object(ratdesk, "_hsleep", lambda s: None), \
                    mock.patch("time.sleep", lambda s: None):
                frames_ready = threading.Event()
                ds = ratdesk.DesktopSession(cli, quality="hd", clip_sync=True)
                orig_apply = ds._apply_frame

                def hooked(head):
                    orig_apply(head)
                    if ds.frames >= 2:
                        frames_ready.set()

                ds._apply_frame = hooked
                try:
                    if ds.frames < 2:
                        ds.resync()
                        self.assertTrue(frames_ready.wait(timeout=8.0), "未收到 2 帧")
                    self.assertTrue(len(ds.take_dirty()) >= 1)
                    ds.input({"op": "mm", "x": 1, "y": 2})
                    ds.input({"op": "mm", "x": 4, "y": 5})
                    ds.input({"op": "md", "btn": 1})
                    ds.input({"op": "mu", "btn": 1})
                    ds.input({"op": "wh", "d": 120})
                    ds.input({"op": "whh", "d": -120})
                    ds.input({"op": "kd", "vk": 0x41})
                    ds.input({"op": "ku", "vk": 0x41})
                    ds.input({"op": "pad_add", "id": 0, "name": "Xbox"})
                    ds.input({"op": "pad", "id": 0, "b": 1})
                    ds.input({"op": "pad_del", "id": 0})
                    ds.set_quality("fluent")
                    ds.set_monitor(1)
                    ds.set_clip_sync(True)
                    ds.send_clip("cli-clip")
                    ds.input({"op": "mr", "dx": 5, "dy": -3})
                    self.assertTrue(rel_done.wait(timeout=5.0), "相对鼠标未送达")
                    ds.set_view_only(True)
                    ds.release_all()
                    _ = ds.take_latency()
                finally:
                    ds.close()
                    ds.thread.join(timeout=3.0)
                    ds.sender.join(timeout=3.0)
            self.assertTrue(any(x[0] == "mr" for x in injected))
            self.assertTrue(any(x[0] == "pad" for x in injected))
        finally:
            cli.close()

        # DesktopSession 异常帧 + JSON 控制事件 + JPEG 解码路径
        class _FakeCli:
            def __init__(self, conns):
                self._conns = list(conns)

            def call(self, op, **kw):
                return {"ok": True, "token": "t1", "quality": "auto", "ack": True,
                        "monitors": [{"x": 0, "y": 0, "w": 8, "h": 8, "primary": True}]}

            def _data_conn(self):
                return self._conns.pop(0)

            def ping_ms(self):
                return 2.5

        c_in, s_in = _make_local_pair()
        c_vw, s_vw = _make_local_pair()
        try:
            fake_gdip = (None, None, lambda jpg, rw, rh: bytearray(b"\x10\x20\x30\x00" * (rw * rh)))
            with mock.patch.object(ratdesk, "_GDIP_JPEG", fake_gdip):
                ds = ratdesk.DesktopSession(_FakeCli([c_in, c_vw]), quality="auto", clip_sync=False)
                try:
                    self.assertEqual(ratdesk.recv_msg(s_in)["mode"], "desktop_input")
                    self.assertEqual(ratdesk.recv_msg(s_vw)["mode"], "desktop_stream")
                    ratdesk.send_msg(s_vw, {"op": "cursor", "shape": "ibeam"})
                    ratdesk.send_msg(s_vw, {"op": "clip", "text": "hello-clip"})
                    ratdesk.send_msg(s_vw, {"op": "paused", "reason": "locked", "msg": "锁屏"})
                    ratdesk.send_msg(s_vw, {"op": "resumed"})
                    ratdesk._send_jpeg_frame(s_vw, 8, 8, 1, (0, 0, 8, 8), b"\xff\xd8JPG\xff\xd9", True)
                    ratdesk.send_msg(s_vw, {"op": "stream_end", "msg": "服务端结束"})
                    ds.thread.join(timeout=5.0)
                    self.assertTrue(ds.closed)
                    self.assertEqual(ds.err, "服务端结束")
                    self.assertEqual(ds.frames, 1)
                    self.assertEqual(ds.cursor_shape, "ibeam")
                    self.assertEqual(ds.remote_clip, "hello-clip")
                    self.assertIsNone(ds.paused)
                finally:
                    ds.close()
                    ds.sender.join(timeout=3.0)
        finally:
            for sk in (c_in, s_in, c_vw, s_vw):
                try:
                    sk.close()
                except OSError:
                    pass

        # 异常包类型与畸形帧校验
        for bad_pkts, expect_sub in (
            ([b"\x99"], "未知"),
            ([ratdesk._frame_header(4, 4, 1, [(0, 0, 4, 4)], True, 65537, 64)], "帧头异常"),
            ([ratdesk._frame_header(4, 4, 1, [(0, 0, 4, 4)], True, 1, 64), b"\x00\x01"], "过短"),
            ([ratdesk._frame_header(4, 4, 1, [(0, 0, 4, 4)], True, 1, 64),
              (99).to_bytes(4, "big") + (64).to_bytes(4, "big") + b"\x00" * 4], "长度不符"),
            ([ratdesk._frame_header(4, 4, 1, [(0, 0, 4, 4)], True, 1, 64),
              (4).to_bytes(4, "big") + (4).to_bytes(4, "big") + b"\x00" * 4], "总量不符"),
        ):
            ci, si = _make_local_pair()
            cv, sv = _make_local_pair()
            try:
                dsx = ratdesk.DesktopSession(_FakeCli([ci, cv]), quality="auto", clip_sync=False)
                try:
                    ratdesk.recv_msg(si)
                    ratdesk.recv_msg(sv)
                    for bp in bad_pkts:
                        sv.sendall(len(bp).to_bytes(4, "big") + bp)
                    dsx.thread.join(timeout=5.0)
                    self.assertTrue(dsx.closed)
                    self.assertIn(expect_sub, dsx.err or "")
                finally:
                    dsx.close()
                    dsx.sender.join(timeout=3.0)
            finally:
                for sk in (ci, si, cv, sv):
                    try:
                        sk.close()
                    except OSError:
                        pass

        # desktop_input_loop 独立覆盖 paused 屏蔽、mon、view 只读、release 全释放与注入异常
        c3, s3 = _make_local_pair()
        rec_ex = {"ro": False, "paused": True, "mons": [], "clip_last": None}
        ex_ev = []
        with mock.patch.object(ratdesk, "_GamepadSession", _FakePads, create=True), \
                mock.patch.object(ratdesk, "_physical_desktop", return_value=(100, 100), create=True), \
                mock.patch.object(ratdesk, "inject_move_abs", side_effect=lambda x, y: ex_ev.append(("mm", x, y)), create=True), \
                mock.patch.object(ratdesk, "inject_key", side_effect=RuntimeError("boom"), create=True), \
                mock.patch.object(ratdesk, "inject_button", side_effect=lambda b, d: ex_ev.append(("btn", b, d)), create=True), \
                mock.patch.object(ratdesk, "clip_set_text", side_effect=OSError("clip-fail"), create=True):
            th3 = threading.Thread(target=ratdesk.desktop_input_loop, args=(s3, rec_ex), daemon=True)
            th3.start()
            ratdesk.send_msg(c3, {"op": "mm", "x": 10, "y": 10})
            rec_ex["paused"] = False
            ratdesk.send_msg(c3, {"op": "mm", "x": 10, "y": 20})
            ratdesk.send_msg(c3, {"op": "kd", "vk": 0x41})
            ratdesk.send_msg(c3, {"op": "clip", "text": "err"})
            ratdesk.send_msg(c3, {"op": "unknown_op"})
            ratdesk.send_msg(c3, {"op": "view", "ro": True})
            ratdesk.send_msg(c3, {"op": "kd", "vk": 0x42})
            ratdesk.send_msg(c3, {"op": "view", "ro": False})
            ratdesk.send_msg(c3, {"op": "release"})
            ratdesk.send_msg(c3, {"op": "bye"})
            self.assertTrue(ratdesk.recv_msg(c3)["ok"])
            c3.close()
            th3.join(timeout=5.0)
        self.assertIn(("mm", 10, 20), ex_ev)
        self.assertIn(("btn", 1, False), ex_ev)

        # desktop_stream_loop auto 自适应缩放 + ValueError 触发 _notify_stream_end
        c_st, s_st = _make_local_pair()
        try:
            fi = {"n": 0}
            f0 = bytearray(b"\x00\x00\x00\x00" * 64)
            f1 = bytearray(b"\xff\xff\xff\x00" * 64)

            class _SlowGrabber:
                def grab(self, scale, x, y, w, h):
                    fi["n"] += 1
                    if fi["n"] > 10:
                        raise ValueError("stop test stream")
                    cur = f1 if (fi["n"] % 2 == 1) else f0
                    prev = f0 if (fi["n"] % 2 == 1) else f1
                    return cur, (None if fi["n"] == 1 else prev), w, h, w, h

                def close(self):
                    pass

            rec = {"quality": "auto", "mons": [{"x": 0, "y": 0, "w": 8, "h": 8, "primary": True}],
                   "mon": 0, "clip_sync": False, "stream_events": queue.Queue()}
            rec["stream_events"].put({"op": "rumble", "id": 0, "lm": 10, "sm": 20})
            clk = {"t": 100.0}

            def fake_perf():
                clk["t"] += 0.05
                return clk["t"]

            got_end = []

            def rloop():
                try:
                    while True:
                        ln_b = ratdesk.recv_exact(c_st, 4)
                        pkt = ratdesk.recv_exact(c_st, int.from_bytes(ln_b, "big"))
                        if pkt[:1] == b"{":
                            m = json.loads(pkt.decode("utf-8"))
                            if m.get("op") == "stream_end":
                                got_end.append(m)
                                return
                except Exception:
                    return

            rth = threading.Thread(target=rloop, daemon=True)
            rth.start()
            with mock.patch.object(ratdesk, "_Grabber", _SlowGrabber, create=True), \
                    mock.patch.object(ratdesk, "cursor_shape", return_value="arrow", create=True), \
                    mock.patch.object(ratdesk, "cursor_state", return_value=("arrow", 1, 2, True), create=True), \
                    mock.patch.object(ratdesk, "_hsleep", lambda s: None), \
                    mock.patch.object(ratdesk, "_wait_wake", lambda ev, t: False), \
                    mock.patch("time.perf_counter", side_effect=fake_perf):
                ratdesk.desktop_stream_loop(s_st, rec)
            rth.join(timeout=5.0)
            self.assertEqual(len(got_end), 1)
            self.assertIn("数据异常", got_end[0]["msg"])
        finally:
            for sk in (c_st, s_st):
                try:
                    sk.close()
                except OSError:
                    pass


if __name__ == "__main__":
    unittest.main()

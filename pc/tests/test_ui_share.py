"""本机共享进程生命周期：只绑定回环地址，不连接或控制任何主机。"""
import json
import os
from pathlib import Path
import queue
import socket
import subprocess
import sys
import tempfile
import threading
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "ratdesk.py"

CLIENT_CHECK = r"""
import sys
sys.path.insert(0, sys.argv[1])
import ratdesk
transport = ratdesk.DirectTransport("127.0.0.1", int(sys.argv[2]))
try:
    ratdesk.Cli(transport, "TEST_ONLY_WRONG_PASSWORD", True)
except ratdesk.RemoteError as exc:
    assert "密码错误" in str(exc)
else:
    raise AssertionError("invalid password accepted")
with transport.open(True) as tls:
    ratdesk.send_msg(tls, {"op": "auth1", "nc": "00" * 16, "ver": ratdesk.PROTO_VER + 1})
    assert not ratdesk.recv_msg(tls)["ok"]
client = ratdesk.Cli(transport, "TEST_ONLY_0123456789", True)
try:
    assert client.app_ver == ratdesk.VERSION
    ratdesk.send_msg(client.tls, {"op": "bye"})
    assert ratdesk.recv_msg(client.tls)["ok"]
finally:
    client.tls.close()
"""


class ShareProcessTests(unittest.TestCase):
    def invoke(self, env, port, expected_ok):
        proc = subprocess.Popen(
            [sys.executable, "-B", str(SCRIPT), "ui-share"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            env=env,
        )
        result = queue.Queue()
        def read_events():
            for line in proc.stdout:
                result.put(line)
        reader = threading.Thread(target=read_events, daemon=True)
        reader.start()
        try:
            proc.stdin.write(json.dumps({"port": port, "password": "TEST_ONLY_0123456789"}).encode() + b"\n")
            proc.stdin.flush()
            try:
                line = result.get(timeout=22)
            except queue.Empty:
                self.fail("ui-share startup timed out")
            response = json.loads(line)
            self.assertEqual(response["ok"], expected_ok)
            self.assertNotIn("password", response)
            if expected_ok:
                self.assertEqual(response["ips"], ["127.0.0.1"])
                self.assertEqual(response["port"], port)
                self.assertTrue(response["ident"])
                self.assertIsNone(proc.poll())
                # Real existing PC client against the published protocol, with isolated TOFU.
                client = subprocess.run(
                    [sys.executable, "-B", "-X", "utf8", "-c", CLIENT_CHECK, str(SCRIPT.parent), str(port)],
                    env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=24,
                )
                self.assertEqual(client.returncode, 0, "real TLS authentication/bye failed")
                for kind, clients in (("auth_failed", 0), ("version_mismatch", 0),
                                      ("connected", 1), ("disconnected", 0)):
                    try:
                        event = json.loads(result.get(timeout=5))
                    except queue.Empty:
                        self.fail("missing session event: " + kind)
                    self.assertEqual(event, {"event": kind, "clients": clients})
            else:
                self.assertEqual(response["error"], "port_busy")
            proc.stdin.close()
            self.assertEqual(proc.wait(timeout=5), 0 if expected_ok else 1)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=5)
            if not proc.stdin.closed:
                proc.stdin.close()
            reader.join(timeout=2)
            proc.stdout.close()
            self.assertFalse(reader.is_alive())

    def test_loopback_ready_and_eof_stop_with_port_conflict(self):
        with tempfile.TemporaryDirectory(prefix="ratdesk-share-test-") as home:
            env = dict(os.environ, HOME=home, USERPROFILE=home, RATDESK_SERVE_LISTEN="127.0.0.1")
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as reservation:
                reservation.bind(("127.0.0.1", 0))
                port = reservation.getsockname()[1]
                reservation.listen(1)
                self.invoke(env, port, False)
            self.invoke(env, port, True)
            # Windows can retain a TIME_WAIT entry after an authenticated connection;
            # test that the listener is gone rather than requiring immediate port reuse.
            with self.assertRaises(OSError):
                with socket.create_connection(("127.0.0.1", port), timeout=1):
                    self.fail("listener still accepts connections")


if __name__ == "__main__":
    unittest.main()

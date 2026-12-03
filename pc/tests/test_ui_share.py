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


class ShareProcessTests(unittest.TestCase):
    def invoke(self, env, port, expected_ok):
        proc = subprocess.Popen(
            [sys.executable, "-B", str(SCRIPT), "ui-share"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            env=env,
        )
        result = queue.Queue()
        reader = threading.Thread(target=lambda: result.put(proc.stdout.readline()), daemon=True)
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
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as check:
                check.bind(("127.0.0.1", port))  # owned service has released its listener.


if __name__ == "__main__":
    unittest.main()

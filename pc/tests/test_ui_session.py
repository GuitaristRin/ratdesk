"""新 UI 控制端真实协议回归：全部限定在本次临时目录及 127.0.0.1。"""
import base64
import json
import os
from pathlib import Path
import queue
import socket
import time
import subprocess
import sys
import tempfile
import threading
import unittest

PC = Path(__file__).resolve().parents[1]
PASSWORD = "TEST_ONLY_SESSION_012345"
SERVER = r"""
import contextlib, json, os, sys, threading
sys.path.insert(0, sys.argv[1])
import ratdesk
wire=sys.stdout
stop=threading.Event()
def watch():
    os.read(sys.stdin.fileno(), 1); stop.set()
threading.Thread(target=watch,daemon=True).start()
def ready(port,ident,ips):
    print(json.dumps({"port":port}),file=wire,flush=True)
with contextlib.redirect_stdout(sys.stderr):
    ratdesk.serve("127.0.0.1",0,"TEST_ONLY_SESSION_012345",sys.argv[2],
                  no_exec=True,stop_event=stop,on_ready=ready)
"""
RELAY = r"""
import contextlib,json,os,sys,threading
sys.path.insert(0,sys.argv[1])
import ratdesk
wire=sys.stdout
stop=threading.Event()
def watch():
    os.read(sys.stdin.fileno(),1);stop.set()
threading.Thread(target=watch,daemon=True).start()
with contextlib.redirect_stdout(sys.stderr):
    ratdesk.relay_server("127.0.0.1",0,"TEST_ONLY_RELAY_PASSWORD",stop_event=stop,
                         on_ready=lambda port:print(json.dumps({"port":port}),file=wire,flush=True))
"""
UNIT = r"""
import base64, threading, zlib, sys
sys.path.insert(0,sys.argv[1])
from ui_session import UiSession, SessionError
class Desktop:
    def __init__(self):
        self.lock=threading.Lock(); self.buf=bytearray([0,1,2,0]*4)
        self.w=self.h=2; self.stride=8; self.gen=1; self.dirty=[(0,0,2,2)]
        self.closed=False; self.remote_clip=None; self.paused=None; self.cursor_shape="arrow"
        self.rtt_ms=1; self.jitter_ms=0; self.scale=1; self.view_only=True; self.events=[]
    def input(self,m):self.events.append(m)
    def release_all(self): self.events.append({"op":"release"})
    def set_view_only(self,v):self.view_only=v
    def close(self): self.closed=True
s=UiSession();d=Desktop();s.desktop=d
frame=s.frame()["frame"]
assert frame["width"]==2 and frame["height"]==2
assert zlib.decompress(base64.b64decode(frame["pixels"]))==bytes(d.buf)
assert s.frame()["frame"] is None
d.buf[12:16]=b"ABCD";d.dirty=[(1,1,1,1)];d.gen=2
p=s.frame()["frame"]
assert (p["x"],p["y"],p["w"],p["h"])==(1,1,1,1)
assert zlib.decompress(base64.b64decode(p["pixels"]))==b"ABCD"
s.input({"events":[{"op":"kd","vk":65}]});assert not d.events
s.desktop_control({"action":"view","viewOnly":False})
s.input({"events":[{"op":"mm","x":1,"y":1},{"op":"kd","vk":65},{"op":"ku","vk":65}]})
assert [e["op"] for e in d.events]==["mm","kd","ku"]
try:s.input({"events":[{"op":"kd","vk":999}]})
except SessionError:pass
else:raise AssertionError("invalid input passed")
s.close()
assert d.closed and d.events[-1]["op"]=="release"
class FakeCli:
    cwd_srv="fixture"
    app_ver="1.18"
    def __init__(self):self.ctl_lock=threading.RLock();self.tls=self
    def settimeout(self,_):pass
    def close(self):pass
    def call(self,op,**kw):
        if op=="exec":return {"ok":True,"out":"fixture output","err":"","code":0,"elapsed":0.001}
        if op=="clip_get":return {"ok":True,"text":"fixture clip"}
        if op=="clip_set":assert kw["text"]=="fixture clip";return {"ok":True}
        if op=="screen":return {"ok":True,"png":base64.b64encode(b"\x89PNG\r\n\x1a\nfixture-only").decode()}
        raise AssertionError(op)
s=UiSession();s.cli=FakeCli()
assert s.dispatch({"op":"terminal","command":"fixture command"})["out"]=="fixture output"
assert s.dispatch({"op":"clip_get"})["text"]=="fixture clip"
assert s.dispatch({"op":"clip_set","text":"fixture clip"})["ok"]
assert s.dispatch({"op":"screen"})["png"]
s.close()
"""


def env_at(home):
    return dict(os.environ, HOME=str(home), USERPROFILE=str(home), PYTHONUTF8="1",
                RATDESK_SERVE_LISTEN="127.0.0.1", RATDESK_SESSION_TEST_LOOPBACK="1")


class Child:
    def __init__(self, args, env):
        self.proc = subprocess.Popen([sys.executable, "-B", "-X", "utf8"] + args,
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL, env=env)
        self.lines = queue.Queue()
        self.progress = []
        def read():
            for line in self.proc.stdout:
                self.lines.put(line)
        self.reader = threading.Thread(target=read, daemon=True)
        self.reader.start()

    def recv(self, timeout=25):
        return json.loads(self.lines.get(timeout=timeout))

    def call(self, op, **kw):
        self.proc.stdin.write(json.dumps({"op": op, **kw}).encode() + b"\n")
        self.proc.stdin.flush()
        deadline = time.monotonic()+25
        while True:
            response=self.recv(timeout=max(0.1,deadline-time.monotonic()))
            if "progress" not in response:return response
            self.progress.append(response["progress"])
            if time.monotonic()>=deadline:raise TimeoutError("transfer response")

    def close(self):
        if not self.proc.stdin.closed:self.proc.stdin.close()
        try:self.proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.proc.kill();self.proc.wait(timeout=5)
        self.reader.join(timeout=2)
        self.proc.stdout.close()


class UiSessionTests(unittest.TestCase):
    def test_real_tls_trust_auth_files_and_disconnect(self):
        with tempfile.TemporaryDirectory(prefix="ratdesk-session-test-") as temp:
            root = Path(temp)
            srv_home, client_home, share, downloads = [root / name for name in ("server", "client", "share", "downloads")]
            for path in (srv_home, client_home, share, downloads):path.mkdir()
            server = Child(["-c", SERVER, str(PC), str(share)], env_at(srv_home))
            client = None
            try:
                port = server.recv()["port"]
                data = client_home / ".ratdesk"
                data.mkdir()
                (data / "hosts.json").write_text(json.dumps([{"name":"Fixture","host":"127.0.0.1","port":port,
                    "mode":"direct","platform":"windows","password":"","relay":"","ident":""}]),encoding="utf-8")
                client = Child([str(PC / "ui_session.py")],env_at(client_home))
                first = client.call("connect",id="Fixture",password=PASSWORD)
                self.assertEqual(first["error"],"trust_required")
                fp=first["fingerprint"]
                self.assertEqual(len(fp),64)
                self.assertFalse((data / "known_hosts.json").exists())
                rejected=client.call("connect",id="Fixture",password="TEST_ONLY_WRONG",fingerprint=fp)
                self.assertEqual(rejected["error"],"auth_failed")
                self.assertFalse((data / "known_hosts.json").exists())
                connected=client.call("connect",id="Fixture",password=PASSWORD,fingerprint=fp,remember=True)
                self.assertEqual(connected["state"]["activeId"],"Fixture")
                saved=json.loads((data/"hosts.json").read_text(encoding="utf-8"))[0]["password"]
                if connected["state"].get("passwordSaved"):
                    self.assertTrue(saved.startswith("dpapi:"))
                else:
                    self.assertEqual(saved,"")  # Not allowed to fall back to plaintext.
                self.assertTrue((data / "known_hosts.json").is_file())
                self.assertEqual(client.call("status")["state"]["activeId"],"Fixture")
                self.assertTrue(client.call("info")["ok"])
                self.assertEqual(client.call("files")["entries"],[])
                self.assertTrue(client.call("mkdir",path="fixture-dir")["ok"])
                source = root / "fixture.txt"; source.write_bytes(b"TEST_ONLY_TRANSFER")
                self.assertTrue(client.call("upload",local=".",paths=[str(source)])["ok"])
                entries=client.call("files")["entries"]
                self.assertEqual({e["n"] for e in entries},{"fixture-dir","fixture.txt"})
                self.assertTrue(client.call("download",local=str(downloads),paths=["fixture.txt"])["ok"])
                self.assertEqual((downloads/"fixture.txt").read_bytes(),source.read_bytes())
                self.assertTrue(any(p["done"]==p["total"] for p in client.progress))
                self.assertEqual(client.call("delete",paths=["../outside"])["error"],"invalid")
                self.assertTrue(client.call("delete",paths=["fixture.txt","fixture-dir"])["ok"])
                self.assertEqual(client.call("files")["entries"],[])
                self.assertTrue(client.call("speed",mb=1)["ok"])
                self.assertIsNone(client.call("disconnect")["state"]["activeId"])
                self.assertEqual(client.call("files")["error"],"not_connected")
                if connected["state"].get("passwordSaved"):
                    self.assertEqual(client.call("connect",id="Fixture",password="")["state"]["activeId"],"Fixture")
                    self.assertIsNone(client.call("disconnect")["state"]["activeId"])
            finally:
                if client:client.close()
                server.close()
            self.assertEqual(server.proc.returncode,0)
            self.assertEqual(client.proc.returncode,0)

    def test_opt_in_relay_registration_authentication_and_stop(self):
        with tempfile.TemporaryDirectory(prefix="ratdesk-relay-test-") as temp:
            root=Path(temp)
            relay_home,target_home,client_home=[root/x for x in ("relay","target","client")]
            for folder in (relay_home,target_home,client_home):folder.mkdir()
            relay=Child(["-c",RELAY,str(PC)],env_at(relay_home))
            target=client=None
            try:
                address="127.0.0.1:%d" % relay.recv()["port"]
                with socket.socket() as reservation:
                    reservation.bind(("127.0.0.1",0));port=reservation.getsockname()[1]
                target=Child([str(PC/"ratdesk.py"),"ui-share"],dict(env_at(target_home),RATDESK_SHARE_TEST_LOOPBACK="1"))
                target.proc.stdin.write(json.dumps({"port":port,"password":PASSWORD,"relay":address,
                    "relayPassword":"TEST_ONLY_RELAY_PASSWORD"}).encode()+b"\n")
                target.proc.stdin.flush()
                ready=target.recv()
                self.assertTrue(ready["ok"] and ready["relayEnabled"])
                deadline=time.monotonic()+10
                while True:
                    event=target.recv(timeout=max(0.1,deadline-time.monotonic()))
                    if event.get("relay")=="ready":break
                    self.assertLess(time.monotonic(),deadline,"relay did not register")
                data=client_home/".ratdesk";data.mkdir()
                (data/"hosts.json").write_text(json.dumps([{"name":"Relay fixture","host":"","port":47777,
                    "mode":"relay","platform":"windows","relay":address,"ident":ready["ident"],"password":""}]),encoding="utf-8")
                client=Child([str(PC/"ui_session.py")],env_at(client_home))
                first=client.call("connect",id="Relay fixture",password=PASSWORD,relayPassword="TEST_ONLY_RELAY_PASSWORD")
                self.assertEqual(first["error"],"trust_required")
                connected=client.call("connect",id="Relay fixture",password=PASSWORD,relayPassword="TEST_ONLY_RELAY_PASSWORD",fingerprint=first["fingerprint"])
                self.assertEqual(connected["state"]["activeId"],"Relay fixture")
                self.assertTrue(client.call("info")["ok"])
                self.assertIsNone(client.call("disconnect")["state"]["activeId"])
                seen=set();deadline=time.monotonic()+5
                while seen!={"connected","disconnected"}:
                    event=target.recv(timeout=max(0.1,deadline-time.monotonic()))
                    if event.get("event") in ("connected","disconnected"):seen.add(event["event"])
                    self.assertLess(time.monotonic(),deadline,"relay session events missing")
            finally:
                if client:client.close()
                if target:target.close()
                relay.close()
            self.assertEqual(relay.proc.returncode,0)
            self.assertEqual(target.proc.returncode,0)
            self.assertEqual(client.proc.returncode,0)

    def test_synthetic_frames_input_view_gate_and_tool_dispatch(self):
        with tempfile.TemporaryDirectory(prefix="ratdesk-session-unit-") as temp:
            child=subprocess.run([sys.executable,"-B","-X","utf8","-c",UNIT,str(PC)],env=env_at(temp),
                                 capture_output=True,timeout=15)
            self.assertEqual(child.returncode,0,child.stderr.decode("utf-8","replace")[-800:])


if __name__ == "__main__":
    unittest.main()

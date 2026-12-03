"""Local hostbook facade tests. Only temporary fictional records; no GUI/network."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "ratdesk.py"
# The monolith has a legacy-data migration at import. Isolate its home before import.
with tempfile.TemporaryDirectory() as isolated:
    with patch.dict(os.environ, {"HOME": isolated, "USERPROFILE": isolated}):
        spec = importlib.util.spec_from_file_location("ratdesk_test_core", SCRIPT)
        core = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(core)

DIRECT = {"name": "Sample PC", "mode": "direct", "platform": "windows",
          "host": "192.0.2.11", "port": 47777, "relay": "", "ident": ""}
RELAY = {"name": "Sample relay host", "mode": "relay", "platform": "other",
         "host": "", "port": 47777, "relay": "relay.example.invalid:47780", "ident": "DEMO-A"}


class HostBookTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.path = Path(self.temporary.name) / "hosts.json"

    def run_request(self, op, **kwargs):
        return core.hostbook_request(str(self.path), {"op": op, **kwargs})

    def test_persistence_create_rename_and_delete(self):
        start = self.run_request("list")
        self.assertEqual(start["devices"], [])
        saved = self.run_request("add", revision=start["revision"], draft=DIRECT)
        self.assertEqual(saved["changedId"], "Sample PC")
        self.assertIsNone(saved["devices"][0]["online"])
        from_disk = json.loads(self.path.read_text(encoding="utf-8"))
        self.assertEqual(from_disk[0]["password"], "")
        changed = self.run_request("update", revision=saved["revision"], id="Sample PC",
                                   draft=dict(DIRECT, name="Renamed"))
        self.assertEqual(changed["devices"][0]["name"], "Renamed")
        self.assertEqual(self.run_request("list")["devices"], changed["devices"])
        self.assertEqual(self.run_request("remove", revision=changed["revision"],
                                          id="Renamed")["devices"], [])
        self.assertEqual(list(self.path.parent.glob(".hosts-*.tmp")), [])

    def test_redaction_and_endpoint_change_clears_existing_test_fields(self):
        fixture = dict(RELAY, password="TEST_ONLY_FAKE_FIELD",
                       relay=RELAY["relay"] + ":TEST_ONLY_FAKE_RELAY", extra="retain")
        core._hostbook_write(str(self.path), [fixture])
        initial = self.run_request("list")
        projected = json.dumps(initial)
        self.assertNotIn("TEST_ONLY_FAKE", projected)
        self.assertNotIn("password", initial["devices"][0])
        renamed = self.run_request("update", revision=initial["revision"], id=RELAY["name"],
                                   draft=dict(RELAY, name="Renamed relay"))
        stored = json.loads(self.path.read_text(encoding="utf-8"))[0]
        self.assertEqual(stored["password"], fixture["password"])
        self.assertEqual(stored["relay"], fixture["relay"])
        self.assertEqual(stored["extra"], "retain")
        self.run_request("update", revision=renamed["revision"], id="Renamed relay",
                         draft=dict(RELAY, name="Renamed relay", ident="DEMO-B"))
        stored = json.loads(self.path.read_text(encoding="utf-8"))[0]
        self.assertEqual(stored["password"], "")
        self.assertEqual(stored["relay"], RELAY["relay"])

    def test_duplicate_stale_busy_and_bad_relay_do_not_modify(self):
        start = self.run_request("list")
        saved = self.run_request("add", revision=start["revision"], draft=DIRECT)
        original = self.path.read_bytes()
        cases = [
            ("stale", {"op": "remove", "id": DIRECT["name"], "revision": start["revision"]}, False),
            ("duplicate", {"op": "add", "revision": saved["revision"], "draft": DIRECT}, False),
            ("native_busy", {"op": "remove", "id": DIRECT["name"], "revision": saved["revision"]}, True),
            ("invalid", {"op": "add", "revision": saved["revision"], "draft": dict(RELAY, relay=RELAY["relay"] + ":TEST_ONLY")}, False),
        ]
        for expected, request, busy in cases:
            with self.subTest(expected=expected):
                with self.assertRaises(core.HostBookError) as caught:
                    core.hostbook_request(str(self.path), request, busy)
                self.assertEqual(caught.exception.code, expected)
                self.assertEqual(self.path.read_bytes(), original)

    def test_malformed_file_not_overwritten(self):
        self.path.write_text("{not-valid-json", encoding="utf-8")
        for op in ("list", "add"):
            with self.assertRaises(core.HostBookError) as caught:
                self.run_request(op, revision="missing", draft=DIRECT)
            self.assertEqual(caught.exception.code, "storage")
        self.assertEqual(self.path.read_text(encoding="utf-8"), "{not-valid-json")

    def test_cli_stdio_reads_only_isolated_fictional_hostbook(self):
        home = Path(self.temporary.name) / "test-home"
        home.mkdir()
        target = home / ".ratdesk" / "hosts.json"
        core._hostbook_write(str(target), [dict(DIRECT, password="TEST_ONLY_FAKE")])
        environment = dict(os.environ, HOME=str(home), USERPROFILE=str(home))
        result = subprocess.run([sys.executable, "-B", str(SCRIPT), "ui-hosts"],
            input=json.dumps({"op": "list"}), text=True, capture_output=True, timeout=12, env=environment)
        self.assertEqual(result.returncode, 0)
        response = json.loads(result.stdout)
        self.assertTrue(response["ok"])
        self.assertEqual(response["snapshot"]["devices"][0]["name"], DIRECT["name"])
        self.assertNotIn("TEST_ONLY", result.stdout)


if __name__ == "__main__":
    unittest.main()

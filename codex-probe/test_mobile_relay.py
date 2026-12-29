import base64
import http.client
import json
import os
import ssl
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from companion import Companion, read_turn
from mobile_relay import FRESHNESS_SECONDS, MobileRelay


class RelayTest(unittest.TestCase):
    def test_phone_preview_selection_and_opt_out_are_bound_to_one_round(self):
        import tkinter as tk
        root = tk.Tk()
        root.withdraw()
        self.addCleanup(root.destroy)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            app = Companion(root, path / "fixture.jsonl")
            self.addCleanup(app.executor.shutdown)
            relay = app.relay = MobileRelay("127.0.0.1", path, port=0)
            self.addCleanup(relay.close)
            pairing = json.loads(base64.urlsafe_b64decode(relay.new_pairing().split(".")[1] + "==="))
            token = relay.pair(pairing["code"])
            turn = {"phase": "running", "round": "a" * 64, "title": "排查解锁提醒",
                    "startedAt": datetime.now(timezone.utc).isoformat(), "checkpoints": ["检查去重", "检查退出"]}

            def refresh(current):
                app.snapshot = current
                app.show(current)
                app.publish()

            refresh(turn)
            self.assertEqual(relay.read(token)[1]["thought"], "")
            self.assertIn(turn["title"], app.preview.cget("text"))
            app.priority.set("检查退出")
            self.assertIn("检查退出", app.preview.cget("text"))
            self.assertEqual(relay.read(token)[1]["thought"], "检查退出")
            app.skip_button.invoke()
            refresh(turn)
            self.assertEqual(relay.read(token), (204, None))
            self.assertNotIn(turn["title"], app.preview.cget("text"))
            refresh({**turn, "round": "b" * 64, "checkpoints": []})
            self.assertEqual(relay.read(token)[1]["thought"], "")
            refresh({**turn, "round": "b" * 64})
            self.assertEqual(relay.read(token)[1]["thought"], "")

    def test_desktop_progress_not_file_writes_controls_phone_freshness(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            relay = MobileRelay("127.0.0.1", path, port=0)
            self.addCleanup(relay.close)
            pairing = json.loads(base64.urlsafe_b64decode(relay.new_pairing().split(".")[1] + "==="))
            token = relay.pair(pairing["code"])
            filename = path / "desktop.jsonl"
            now = datetime.now(timezone.utc)
            old = now - timedelta(minutes=5)
            rows = [
                {"type": "session_meta", "payload": {"originator": "Codex Desktop", "id": "fixture"}},
                {"type": "event_msg", "timestamp": old.isoformat(),
                 "payload": {"type": "task_started", "turn_id": "active"}},
                {"type": "response_item", "timestamp": old.isoformat(), "payload": {
                    "type": "message", "role": "user", "content": [{"type": "input_text", "text": "排查安卓重复提醒"}]}},
            ]

            def phone(events, modified):
                filename.write_text("".join(json.dumps(row) + "\n" for row in rows + events), encoding="utf-8")
                os.utime(filename, (modified.timestamp(), modified.timestamp()))
                relay.publish(read_turn(filename))
                return relay.read(token)[0]

            progress = {"type": "event_msg", "timestamp": now.isoformat(), "payload": {
                "type": "item_completed", "turn_id": "active", "item": {"type": "CommandExecution"}}}
            self.assertEqual(phone([progress], old), 200)
            self.assertEqual(phone([], now), 204)
            self.assertEqual(phone([{**progress, "payload": {**progress["payload"], "turn_id": "other"}},
                                    {**progress, "payload": {"type": "token_count", "turn_id": "active"}}], now), 204)
            for end in ("task_complete", "turn_aborted"):
                closed = {**progress, "payload": {"type": end, "turn_id": "active"}}
                self.assertEqual(phone([progress, closed, progress], now), 204)
            for blocked in ("帮我修一下", "请联系 13800000000 核对 8 个测试用例", "核对报价 8000 元"):
                rows[2]["payload"]["content"][0]["text"] = blocked
                self.assertEqual(phone([progress], now), 204)

    def test_paired_phone_sees_only_fresh_turns_and_can_be_revoked(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            relay = MobileRelay("127.0.0.1", path, port=0)
            self.addCleanup(relay.close)
            context = ssl.create_default_context(cafile=path / "phone-cert.pem")
            context.check_hostname = False

            def request(method, route, *, code=None, token=None):
                headers = {"Authorization": f"Bearer {token}"} if token else {}
                body = json.dumps({"code": code}) if code else None
                connection = http.client.HTTPSConnection("127.0.0.1", relay.port, context=context, timeout=2)
                try:
                    connection.request(method, route, body=body, headers=headers)
                    response = connection.getresponse()
                    raw = response.read()
                    return response.status, json.loads(raw) if raw else None
                finally:
                    connection.close()

            self.assertEqual(request("GET", "/state"), (401, None))
            pairing = json.loads(base64.urlsafe_b64decode(relay.new_pairing().split(".")[1] + "==="))
            self.assertEqual(pairing["pin"], relay.fingerprint)
            self.assertEqual(request("POST", "/pair", code="wrong"), (403, None))
            status, credential = request("POST", "/pair", code=pairing["code"])
            self.assertEqual(status, 200)
            token = credential["token"]
            self.assertEqual(request("POST", "/pair", code=pairing["code"]), (403, None))
            self.assertEqual(request("GET", "/state", token=token), (204, None))

            turn = {
                "phase": "running", "round": "a" * 64, "task": "private full prompt",
                "title": "验证解锁提醒", "checkpoints": ["验证关闭", "验证断网"],
                "startedAt": (datetime.now(timezone.utc) - timedelta(seconds=5)).isoformat(),
            }
            relay.publish(turn)
            status, state = request("GET", "/state", token=token)
            self.assertEqual(status, 200)
            self.assertEqual(state["title"], "验证解锁提醒")
            self.assertEqual(state["thought"], "")
            self.assertGreaterEqual(state["startedAgoMs"], 5000)
            self.assertGreater(state["validForMs"], 0)
            self.assertNotIn("task", state)
            relay.publish(turn, selected="验证断网")
            selected = request("GET", "/state", token=token)[1]
            self.assertEqual(selected["thought"], "验证断网")
            self.assertGreater(selected["version"], state["version"])
            new_code = json.loads(base64.urlsafe_b64decode(relay.new_pairing().split(".")[1] + "==="))["code"]
            replacement = request("POST", "/pair", code=new_code)[1]["token"]
            self.assertEqual(request("GET", "/state", token=token), (401, None))
            token = replacement
            self.assertEqual(request("GET", "/state", token=token)[1]["round"], state["round"])
            expired = datetime.now(timezone.utc) - timedelta(seconds=FRESHNESS_SECONDS + 1)
            relay.publish({**turn, "startedAt": expired.isoformat()})
            self.assertEqual(request("GET", "/state", token=token), (204, None))
            relay.publish({**turn, "phase": "ready"})
            self.assertEqual(request("GET", "/state", token=token), (204, None))
            self.assertEqual(request("POST", "/unpair", token=token), (204, None))
            self.assertEqual(request("GET", "/state", token=token), (401, None))
            self.assertFalse((path / "phone-device").exists())


if __name__ == "__main__":
    unittest.main()

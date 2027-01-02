import http.client
import importlib.util
import json
from pathlib import Path
import threading
import unittest
from unittest.mock import Mock, patch

SPEC = importlib.util.spec_from_file_location("desktop_agent", Path(__file__).resolve().parents[1] / "desktop_agent.py")
bridge = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(bridge)


class DesktopAgentTest(unittest.TestCase):
    def setUp(self):
        self.agent = Mock(return_value="ok")
        self.server = bridge.DesktopServer(("127.0.0.1", 0), bridge.handler("test-token", self.agent))
        self.thread = threading.Thread(target=self.server.serve_forever, args=(0.01,), daemon=True)
        self.thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.thread.join)
        self.addCleanup(self.server.shutdown)

    def post(self, payload, path="/mcp", **headers):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=2)
        try:
            conn.request("POST", path, json.dumps(payload), {"Authorization": "Bearer test-token", **headers})
            reply = conn.getresponse()
            return reply.status, reply.read()
        finally:
            conn.close()

    def test_rejects_wrong_token_origin_path_or_size(self):
        self.assertEqual(401, self.post({}, Authorization="Bearer wrong")[0])
        self.assertEqual(403, self.post({}, Origin="https://example.org")[0])
        self.assertEqual(403, self.post({}, path="/other")[0])
        self.assertEqual(413, self.post("x" * 35000)[0])
        self.assertEqual(400, self.post({"jsonrpc": "2.0", "method": "tools/call"})[0])
        self.agent.assert_not_called()

    def task(self, **args):
        return json.loads(self.post({"id": 1, "jsonrpc": "2.0", "method": "tools/call",
                                     "params": {"name": "desktop_task", "arguments": args}})[1])["result"]

    @patch.object(bridge, "approve", return_value=True)
    def test_unknown_argument_and_invalid_text_never_prompt_or_reach_agent(self, approve):
        for args in ({"task": "x", "url": "http://other"}, {"task": 1}, {"task": " "}, {"task": "a" * 2001}):
            self.assertTrue(self.task(**args)["isError"])
        approve.assert_not_called()
        self.agent.assert_not_called()

    @patch.object(bridge, "approve", return_value=True)
    def test_timeout_does_not_retry_or_expose_details(self, approve):
        self.agent.side_effect = TimeoutError("private")
        reply = self.task(task="run")
        self.assertTrue(reply["isError"])
        self.assertNotIn("private", str(reply))
        self.agent.assert_called_once_with("run")

    @patch.object(bridge, "approve", return_value=False)
    def test_denied_request_never_reaches_agent(self, approve):
        self.assertTrue(self.task(task="run")["isError"])
        self.agent.assert_not_called()

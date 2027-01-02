"""Run a single-user Mika MCP bridge to a local desktop agent over adb reverse."""
import argparse
import hmac
import http.client
import json
import os
import secrets
import select
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

TOOL = {
    "name": "desktop_task",
    "description": "Ask the paired desktop agent to perform a task. Requires confirmation on the computer. May change files or use external services.",
    "inputSchema": {
        "type": "object",
        "properties": {"task": {"type": "string", "minLength": 1, "maxLength": 2000}},
        "required": ["task"],
        "additionalProperties": False,
    },
    "annotations": {"readOnlyHint": False, "destructiveHint": True, "idempotentHint": False},
}


def approve(task):
    # Never interpret terminal control sequences from a tool argument.
    safe = "".join(c if c.isprintable() else ascii(c)[1:-1] for c in task)
    code = secrets.token_hex(3)
    print(f"\nDesktop task: {safe}\nType {code} within 15s to run, or Enter to deny.", flush=True)
    return bool(select.select([sys.stdin], [], [], 15)[0]) and sys.stdin.readline().strip() == code


def send_task(port, model, key, task):
    # No redirects, environment proxies, user-provided URLs or automatic retries.
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=35)
    try:
        data = json.dumps({"model": model, "messages": [{"role": "user", "content": task}], "stream": False})
        connection.request("POST", "/v1/chat/completions", data,
                           {"Authorization": "Bearer " + key, "Content-Type": "application/json"})
        response = connection.getresponse()
        if response.status != 200:
            raise ValueError("agent failed")
        body = response.read(262145)
        if len(body) > 262144:
            raise ValueError("oversized reply")
        text = json.loads(body)["choices"][0]["message"]["content"]
        if not isinstance(text, str) or not text.strip():
            raise ValueError("empty reply")
        return text if len(text) <= 8000 else text[:8000] + "\n[truncated]"
    finally:
        connection.close()


def result(text, error=False):
    return {"content": [{"type": "text", "text": text}], "isError": error}


def dispatch(method, params, call_agent):
    if method == "initialize":
        return {"protocolVersion": "2025-03-26", "capabilities": {"tools": {}},
                "serverInfo": {"name": "mika-desktop", "version": "1"}}
    if method == "tools/list":
        return {"tools": [TOOL]}
    if method == "ping":
        return {}
    if method != "tools/call":
        return None
    args = params.get("arguments")
    if params.get("name") != TOOL["name"] or not isinstance(args, dict) or set(args) != {"task"}:
        return result("Expected desktop_task with only a task string.", True)
    task = args["task"]
    if not isinstance(task, str) or not task.strip() or len(task) > 2000:
        return result("Invalid desktop task.", True)
    if not approve(task):
        return result("Desktop did not approve. Nothing was submitted.", True)
    try:
        return result(call_agent(task))
    except (OSError, ValueError, TypeError, KeyError, IndexError, http.client.HTTPException):
        return result("Desktop outcome unknown. Check the computer before repeating.", True)


def handler(token, call_agent):
    class Bridge(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            if self.path != "/mcp" or self.headers.get("Origin") is not None:
                return self.send_error(403)
            supplied = self.headers.get("Authorization", "")
            if not hmac.compare_digest(supplied.encode("latin-1"), ("Bearer " + token).encode("ascii")):
                return self.send_error(401)
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 32768 or self.headers.get("Transfer-Encoding") is not None:
                    return self.send_error(413)
                msg = json.loads(self.rfile.read(length))
                if not isinstance(msg, dict) or msg.get("jsonrpc") != "2.0" or not isinstance(msg.get("params", {}), dict):
                    return self.send_error(400)
                if "id" not in msg and msg.get("method") == "notifications/initialized":
                    self.send_response(202)
                    self.end_headers()
                    return
                if type(msg.get("id")) not in (int, str):
                    return self.send_error(400)
            except (ValueError, RecursionError):
                return self.send_error(400)
            output = dispatch(msg.get("method"), msg.get("params", {}), call_agent)
            reply = {"jsonrpc": "2.0", "id": msg["id"]}
            if output is None:
                reply["error"] = {"code": -32601, "message": "Method not found"}
            else:
                reply["result"] = output
            body = json.dumps(reply).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    return Bridge


class DesktopServer(HTTPServer):
    def get_request(self):
        sock, addr = super().get_request()
        sock.settimeout(5)
        return sock, addr


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--agent-port", type=int, default=8642)
    parser.add_argument("--model", default="hermes-agent")
    parser.add_argument("--port", type=int, default=18766)
    args = parser.parse_args()
    key = os.environ.get("MIKA_DESKTOP_AGENT_KEY", "").strip()
    if not key or not 1 <= args.agent_port <= 65535 or not 0 <= args.port <= 65535:
        parser.error("Set MIKA_DESKTOP_AGENT_KEY and specify valid ports")
    if os.name != "posix":
        parser.error("Run on macOS or Linux with an interactive terminal")
    token = secrets.token_urlsafe(32)

    def call_agent(task):
        return send_task(args.agent_port, args.model, key, task)

    with DesktopServer(("127.0.0.1", args.port), handler(token, call_agent)) as server:
        print(f"http://127.0.0.1:{server.server_port}/mcp\nToken: {token}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()

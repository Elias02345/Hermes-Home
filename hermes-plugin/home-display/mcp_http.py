"""Small MCP server (streamable HTTP, JSON answers) with the same tools, for Home Assistant, Claude and others.

POST /mcp with "Authorization: Bearer <token>". POST /announce {"text", "device"?} is a shortcut for automations.
"""

from __future__ import annotations

import hmac
import json
import logging
import secrets
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from . import tools

logger = logging.getLogger(__name__)
VERSIONS = ("2025-06-18", "2025-03-26", "2024-11-05")


def token() -> str:
    """Generated once, readable only by the owner; part of the plugin data (sacred path)."""
    from plugins.plugin_storage import plugin_data_dir
    path = plugin_data_dir("home-display") / "mcp.token"
    if not path.exists():
        path.write_text(secrets.token_urlsafe(32))
        try:
            path.chmod(0o600)
        except OSError:
            pass
    return path.read_text().strip()


def handle(msg: dict) -> dict | None:
    """One JSON-RPC message; None for notifications."""
    method, mid, params = msg.get("method"), msg.get("id"), msg.get("params") or {}
    if mid is None:
        return None
    if method == "initialize":
        asked = params.get("protocolVersion")
        result = {"protocolVersion": asked if asked in VERSIONS else VERSIONS[0], "capabilities": {"tools": {}},
                  "serverInfo": {"name": "home-display", "version": "0.1.0"}}
    elif method == "ping":
        result = {}
    elif method == "tools/list":
        result = {"tools": [{"name": s["name"], "description": s["description"], "inputSchema": s["parameters"]}
                            for s in (tools.DEVICES, tools.CALL)]}
    elif method == "tools/call":
        fn = {"home_devices": tools.devices, "home_device_call": tools.call}.get(params.get("name"))
        if fn is None:
            return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32602, "message": "unknown tool"}}
        out = fn(params.get("arguments") or {})
        result = {"content": [{"type": "text", "text": json.dumps(out, ensure_ascii=False)}], "isError": "error" in out}
    else:
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": "method not found"}}
    return {"jsonrpc": "2.0", "id": mid, "result": result}


class _Handler(BaseHTTPRequestHandler):
    secret = ""

    def log_message(self, *args):
        pass

    def _reply(self, code: int, body=None):
        data = b"" if body is None else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        if data:
            self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self._reply(200 if self.path == "/health" else 405, {"ok": True} if self.path == "/health" else None)

    def do_POST(self):
        given = self.headers.get("Authorization", "").removeprefix("Bearer ").strip()
        if not hmac.compare_digest(given.encode(), self.secret.encode()):
            return self._reply(401, {"error": "unauthorized"})
        try:
            size = int(self.headers.get("Content-Length") or 0)
            if size > 1 << 20:
                return self._reply(413)
            msg = json.loads(self.rfile.read(size) or b"{}")
            if self.path == "/announce":
                targets = [msg["device"]] if msg.get("device") else [d["id"] for d in tools.devices().get("devices", [])]
                return self._reply(200, {"results": [tools.call({"device": t, "action": "announce", "args": {"text": str(msg["text"])}}) for t in targets]})
            if self.path != "/mcp":
                return self._reply(404)
            if isinstance(msg, list):
                out = [r for r in map(handle, msg) if r is not None]
            else:
                out = handle(msg)
        except (ValueError, KeyError, TypeError, AttributeError) as e:
            return self._reply(400, {"error": str(e)})
        self._reply(202) if not out else self._reply(200, out)


def start(host: str, port: int) -> ThreadingHTTPServer:
    server = ThreadingHTTPServer((host, port), type("Handler", (_Handler,), {"secret": token()}))
    server.daemon_threads = True
    threading.Thread(target=server.serve_forever, name="home-display-mcp", daemon=True).start()
    logger.info("home_display MCP on http://%s:%s/mcp", host, port)
    return server

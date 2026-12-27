#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gtnhrts <-> WorkBuddy MCP 协议桥。

WorkBuddy 只说 MCP (JSON-RPC 2.0, streamableHttp)，而 gtnhrts 暴露的是
OpenAI 风格 REST API (127.0.0.1:25575/api/v1)。本桥在中间做协议转换：

    WB --MCP--> [本桥 :25576/mcp] --REST--> [gtnhrts :25575/api/v1]

映射：
  initialize          -> 本地应答（声明 tools 能力）
  tools/list          -> GET  /api/v1/tools       (OpenAI function -> MCP tool)
  tools/call          -> POST /api/v1/tools/call  (结果包成 MCP content)
  ping / notifications -> 本地应答

不改动 gtnhrts 任何源码，不打包，不重启游戏。
"""
import json
import sys
import uuid
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

GTN_BASE = "http://127.0.0.1:25575/api/v1"
LISTEN = ("127.0.0.1", 25576)
PROTOCOL_VERSION = "2025-03-26"
SERVER_NAME = "gtnhrts-mcp-bridge"
SERVER_VERSION = "1.0.0"

# 可选：gtnhrts Bearer token（若游戏里设了）用环境变量传入
GTN_TOKEN = ""


def log(msg):
    print("[wb-mcp-bridge] " + str(msg), flush=True)


def gtn_request(path, method="GET", payload=None, timeout=30):
    """调用 gtnhrts REST，返回解析后的 JSON（失败返回 None）。"""
    url = GTN_BASE + path
    data = None
    headers = {"Accept": "application/json"}
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if GTN_TOKEN:
        headers["Authorization"] = "Bearer " + GTN_TOKEN
        headers["X-API-Key"] = GTN_TOKEN
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "replace")
        return json.loads(raw) if raw.strip() else None
    except Exception as e:
        log("gtnhrts request failed: %s %s -> %s" % (method, path, e))
        return None


def openai_tools_to_mcp(tools):
    """OpenAI function calling 定义 -> MCP tools/list 定义。"""
    out = []
    for t in tools or []:
        try:
            fn = t.get("function", {}) if isinstance(t, dict) else {}
            name = fn.get("name") or t.get("name")
            if not name:
                continue
            out.append({
                "name": name,
                "description": fn.get("description") or t.get("description") or "",
                "inputSchema": fn.get("parameters") or {"type": "object", "properties": {}},
            })
        except Exception:
            continue
    return out


def do_tools_list():
    data = gtn_request("/tools", "GET", timeout=15)
    if data is None:
        return {"tools": [], "_error": "无法连接 gtnhrts (127.0.0.1:25575)。请确认游戏已启动且在 UI 里开启了本地 HTTP API。"}
    tools = data.get("tools", []) if isinstance(data, dict) else data
    return {"tools": openai_tools_to_mcp(tools)}


def do_tools_call(name, arguments):
    payload = {"name": name, "arguments": arguments or {}}
    data = gtn_request("/tools/call", "POST", payload, timeout=120)
    if data is None:
        text = "调用 gtnhrts 失败：无法连接 127.0.0.1:25575（游戏未启动或本地 HTTP API 未开启）"
        return {"content": [{"type": "text", "text": text}], "isError": True}
    if isinstance(data, dict):
        text = json.dumps(data, ensure_ascii=False, indent=2)
        is_err = bool(data.get("ok") is False or data.get("error"))
    else:
        text = str(data)
        is_err = False
    return {"content": [{"type": "text", "text": text}], "isError": is_err}


def rpc_success(id_, result):
    return {"jsonrpc": "2.0", "id": id_, "result": result}


def rpc_error(id_, code, message):
    return {"jsonrpc": "2.0", "id": id_, "error": {"code": code, "message": message}}


def dispatch(msg):
    """处理单条 JSON-RPC 消息，返回 (payload_or_None, session_id_or_None)。"""
    if not isinstance(msg, dict):
        return rpc_error(None, -32600, "Invalid Request"), None
    id_ = msg.get("id")
    method = msg.get("method", "")
    params = msg.get("params") or {}
    notification = id_ is None

    if method == "initialize":
        sid = uuid.uuid4().hex
        caps = {"tools": {"listChanged": False}}
        result = {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": caps,
            "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
        }
        return rpc_success(id_, result), sid

    if method in ("notifications/initialized", "notifications/cancelled"):
        return None, None
    if method == "ping":
        return (None if notification else rpc_success(id_, {})), None

    if method == "tools/list":
        return rpc_success(id_, do_tools_list()), None
    if method == "tools/call":
        name = params.get("name", "") if isinstance(params, dict) else ""
        args = params.get("arguments", {}) if isinstance(params, dict) else {}
        return rpc_success(id_, do_tools_call(name, args)), None

    if method in ("resources/list", "prompts/list"):
        return rpc_success(id_, {"resources": [], "prompts": []}), None

    if notification:
        return None, None
    return rpc_error(id_, -32601, "Method not found: " + method), None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass  # 静默访问日志

    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, Mcp-Session-Id, MCP-Protocol-Version")
        self.send_header("Access-Control-Expose-Headers", "Mcp-Session-Id")

    def _json(self, status, obj, sid=None):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self._cors()
        if sid:
            self.send_header("Mcp-Session-Id", sid)
        self.end_headers()
        self.wfile.write(body)

    def _empty(self, status):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self._cors()
        self.end_headers()

    def do_OPTIONS(self):
        self._empty(204)

    def do_DELETE(self):
        self._empty(204)

    def do_GET(self):
        # streamableHttp 的 SSE 通道：保持连接，仅发心跳注释
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "keep-alive")
        self._cors()
        self.end_headers()
        try:
            while True:
                self.wfile.write(b": keepalive\n\n")
                self.wfile.flush()
                import time
                time.sleep(15)
        except Exception:
            pass

    def do_POST(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0:
            self._json(400, rpc_error(None, -32700, "Empty request body"))
            return
        raw = self.rfile.read(length).decode("utf-8", "replace")
        try:
            msg = json.loads(raw)
        except Exception as e:
            self._json(400, rpc_error(None, -32700, "Parse error: " + str(e)))
            return

        if isinstance(msg, list):
            results, sid_out = [], None
            for m in msg:
                r, s = dispatch(m)
                if r is not None:
                    results.append(r)
                if s:
                    sid_out = s
            if not results:
                self._empty(202)
            else:
                self._json(200, results, sid_out)
            return

        result, sid = dispatch(msg)
        if result is None:
            self._empty(202)
        else:
            self._json(200, result, sid)


def main():
    log("gtnhrts MCP bridge -> WB on http://%s:%d/mcp" % LISTEN)
    log("forwarding to gtnhrts REST on %s" % GTN_BASE)
    srv = ThreadingHTTPServer(LISTEN, Handler)
    srv.daemon_threads = True
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        log("stopped")
        srv.shutdown()


if __name__ == "__main__":
    main()

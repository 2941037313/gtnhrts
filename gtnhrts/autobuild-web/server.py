#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""GTNH-RTS 自动建造 · 外部控制台（静态页面 + 游戏内 API 反向代理）

用法:
    python server.py
    python server.py --port 8787 --api http://127.0.0.1:25575/api/v1 --token <Bearer token>
    python server.py --api http://127.0.0.1:25575/api/v1 --open

然后浏览器打开 http://127.0.0.1:8787/ 。

页面所有 /api/* 请求都由本服务转发到游戏内本地 HTTP API
(默认 http://127.0.0.1:25575/api/v1，即模组的 "AI 本地服务")。
游戏里只要开启了本地服务（默认端口 25575），不需要任何额外插件。
"""

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
API_BASE = "http://127.0.0.1:25575/api/v1"
TOKEN = ""
HOT_RELOAD = True


def _hot_stamp():
    """Latest mtime_ns over the static page files; polled by hot.js for auto-reload."""
    best = 0
    for root, dirs, files in os.walk(HERE):
        dirs[:] = [d for d in dirs if d != "__pycache__"]
        for name in files:
            if not name.lower().endswith((".html", ".js", ".css")):
                continue
            try:
                m = os.stat(os.path.join(root, name)).st_mtime_ns
            except OSError:
                continue
            if m > best:
                best = m
    return best

MIME = {
    ".html": "text/html; charset=utf-8",
    ".js": "application/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8",
    ".json": "application/json; charset=utf-8",
    ".svg": "image/svg+xml",
    ".png": "image/png",
    ".ico": "image/x-icon",
    ".md": "text/markdown; charset=utf-8",
}


class Handler(BaseHTTPRequestHandler):
    server_version = "GtnhRtsAutoBuildWeb/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        if "/api/" in (self.path or ""):
            sys.stderr.write("[api] %s\n" % (fmt % args))

    def _send(self, status, body, ctype="application/json; charset=utf-8"):
        if isinstance(body, str):
            body = body.encode("utf-8")
        try:
            self.send_response(status)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _proxy(self):
        suffix = self.path[len("/api/"):]
        url = API_BASE.rstrip("/") + "/" + suffix
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length > 0 else None
        req = urllib.request.Request(url, data=body, method=self.command)
        req.add_header("Content-Type", self.headers.get("Content-Type") or "application/json")
        if TOKEN:
            req.add_header("Authorization", "Bearer " + TOKEN)
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                ctype = resp.headers.get("Content-Type") or "application/json; charset=utf-8"
                self._send(resp.status, resp.read(), ctype)
        except urllib.error.HTTPError as e:
            try:
                data = e.read()
            except Exception:
                data = json.dumps({"ok": False, "error": str(e)}).encode("utf-8")
            self._send(e.code, data, "application/json; charset=utf-8")
        except Exception as e:  # connection refused / timeout ...
            data = json.dumps(
                {"ok": False, "error": "in-game API unreachable (%s): %s" % (url, e)},
                ensure_ascii=False,
            ).encode("utf-8")
            self._send(502, data)

    def _proxy_foreman(self):
        """转发 rtsforeman 遥测服务（25576）：JourneyMap 俯拍图 tiles / tile PNG。"""
        url = "http://127.0.0.1:25576" + self.path
        try:
            with urllib.request.urlopen(url, timeout=30) as resp:
                self._send(resp.status, resp.read(), resp.headers.get("Content-Type") or "application/octet-stream")
        except Exception as e:
            self._send(502, json.dumps({"ok": False, "error": str(e)}).encode("utf-8"),
                       "application/json; charset=utf-8")

    def do_GET(self):
        if self.path.startswith("/api/"):
            return self._proxy()
        if self.path.startswith("/rtsforeman/"):
            return self._proxy_foreman()
        path = self.path.split("?", 1)[0]
        if path == "/__hot":
            payload = {"enabled": bool(HOT_RELOAD), "stamp": str(_hot_stamp()) if HOT_RELOAD else ""}
            return self._send(200, json.dumps(payload), "application/json; charset=utf-8")
        dist = os.path.join(HERE, "dist")
        if path in ("", "/"):
            fp = os.path.join(dist, "index.html")
            if not os.path.isfile(fp):
                fp = os.path.join(HERE, "index.html")
        else:
            rel = os.path.normpath(path.lstrip("/")).replace("\\", "/")
            if rel.startswith("..") or rel.startswith("/"):
                return self.send_error(403)
            fp = os.path.join(HERE, rel)
            if not os.path.isfile(fp):
                fp = os.path.join(dist, rel)
            if not os.path.isfile(fp):
                # SPA fallback: unknown path -> dist/index.html (vue-router hash mode 用不到，但无害)
                fp = os.path.join(dist, "index.html")
            if not os.path.isfile(fp):
                return self.send_error(404)
        ctype = MIME.get(os.path.splitext(fp)[1].lower(), "application/octet-stream")
        with open(fp, "rb") as f:
            data = f.read()
        self._send(200, data, ctype)

    def do_POST(self):
        if self.path.startswith("/api/"):
            return self._proxy()
        self._send(405, json.dumps({"ok": False, "error": "Method Not Allowed"}))

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, X-API-Key")
        self.send_header("Content-Length", "0")
        self.end_headers()


class QuietThreadingHTTPServer(ThreadingHTTPServer):
    """ThreadingHTTPServer that doesn't dump a traceback for client keep-alive resets."""

    daemon_threads = True

    def handle_error(self, request, client_address):
        exc = sys.exc_info()[1]
        if isinstance(exc, (ConnectionResetError, BrokenPipeError, ConnectionAbortedError)):
            return
        super().handle_error(request, client_address)


def main():
    global API_BASE, TOKEN, HOT_RELOAD
    ap = argparse.ArgumentParser(description="GTNH-RTS autobuild external console")
    ap.add_argument("--host", default="127.0.0.1", help="bind host (default 127.0.0.1)")
    ap.add_argument("--port", type=int, default=8787, help="bind port (default 8787)")
    ap.add_argument("--api", default=API_BASE, help="in-game API base (default %(default)s)")
    ap.add_argument("--token", default=os.environ.get("GTNHRTS_API_TOKEN", ""),
                    help="optional in-game API bearer token")
    ap.add_argument("--open", action="store_true", help="open the page in the browser")
    ap.add_argument("--no-hot", dest="hot", action="store_false",
                    help="disable the dev auto-reload poll (/__hot)")
    args = ap.parse_args()
    API_BASE = args.api.rstrip("/")
    TOKEN = (args.token or "").strip()
    HOT_RELOAD = args.hot

    srv = QuietThreadingHTTPServer((args.host, args.port), Handler)
    url = "http://%s:%d/" % (args.host, args.port)
    print("GTNH-RTS autobuild console: %s  ->  in-game API %s" % (url, API_BASE))
    if args.open:
        try:
            import webbrowser
            webbrowser.open(url)
        except Exception:
            pass
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

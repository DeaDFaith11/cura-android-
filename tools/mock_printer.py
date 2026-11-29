"""Tiny mock of OctoPrint + Moonraker endpoints for local connectivity tests.

Run: python tools/mock_printer.py
Listens on 0.0.0.0:18080 and logs uploads to C:/Temp/opencode/uploads.
"""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

LOG = Path("C:/Temp/opencode/uploads")
LOG.mkdir(parents=True, exist_ok=True)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        print(f"{self.command} {self.path} -> {args[1] if len(args) > 1 else ''}")

    def reply(self, code, payload):
        body = json.dumps(payload).encode("utf-8") if payload is not None else b""
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if body:
            self.wfile.write(body)

    def read_body(self):
        size = int(self.headers.get("Content-Length", 0))
        return self.rfile.read(size) if size else b""

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/api/version":
            self.reply(200, {"server": "1.10.3", "api_version": "1.9.0"})
        elif path == "/api/job":
            self.reply(200, {
                "state": "Operational",
                "job": {"file": {"name": "cura-mobile.gcode"}},
                "progress": {"completion": 0.42},
            })
        elif path == "/server/info":
            self.reply(200, {"result": {"hostname": "mock-klipper"}})
        elif path == "/printer/objects/query":
            self.reply(200, {"result": {"status": {
                "print_stats": {"state": "printing", "filename": "cura-mobile.gcode"},
                "virtual_sdcard": {"progress": 0.42},
            }}})
        else:
            self.reply(404, {"error": "not found"})

    def do_POST(self):
        body = self.read_body()
        path = self.path.split("?", 1)[0]
        if path in ("/api/files/local", "/server/files/upload"):
            name = "uploaded.gcode"
            marker = 'filename="'
            if marker in body.decode("utf-8", "ignore"):
                name = body.decode("utf-8", "ignore").split(marker, 1)[1].split('"', 1)[0]
            (LOG / name.replace("/", "_")).write_bytes(body)
            print(f"UPLOAD {path}: {name} ({len(body)} bytes), key={self.headers.get('X-Api-Key')}")
            if path.startswith("/api"):
                self.reply(201, {"files": {"local": {"name": name}}})
            else:
                self.reply(200, {"result": {"filename": name}})
        elif path in ("/api/printer/command", "/printer/print/start"):
            print(f"PRINT COMMAND {path}: {body.decode('utf-8', 'ignore')}")
            self.reply(200, {"ok": True})
        else:
            self.reply(404, {"error": "not found"})


if __name__ == "__main__":
    print("Mock printer listening on http://0.0.0.0:18080")
    ThreadingHTTPServer(("0.0.0.0", 18080), Handler).serve_forever()

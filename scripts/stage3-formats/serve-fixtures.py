#!/usr/bin/env python3
"""Serve deterministic seekable HTTP responses for the generated audio fixtures."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import sys

ROOT = Path(sys.argv[1])


class FixtureHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        name = self.path.removeprefix("/")
        if not re.fullmatch(r"[a-z0-9-]+\.[a-z0-9]+", name) or not (ROOT / name).is_file():
            self.send_error(404)
            return
        body = (ROOT / name).read_bytes()
        header = self.headers.get("Range")
        if header:
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", header)
            if not match or int(match[1]) >= len(body):
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{len(body)}")
                self.end_headers()
                return
            start = int(match[1])
            end = min(int(match[2]), len(body) - 1) if match[2] else len(body) - 1
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(body)}")
            body = body[start:end + 1]
        else:
            self.send_response(200)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass


with ThreadingHTTPServer(("127.0.0.1", 0), FixtureHandler) as server:
    print(server.server_port, flush=True)
    server.serve_forever()

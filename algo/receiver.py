"""Receives recordings pushed by the watch over the local network, and serves OTA updates to it (development tool).

GET  /size?session=S&file=F             -> current byte size of that file here (0 if new)
POST /upload?session=S&file=F&offset=N  body = bytes; appended only if N == current size, else 409 + size
GET  /ota/version, /ota/link.apk        -> files from the OTA folder, for the watch app's "Update" button
Only accepts simple names (letters, digits, dash, dot).

Usage:
    python3 receiver.py [--bind 0.0.0.0] [--port 8765] [--root ./recordings/live] [--ota ./recordings/ota]

Then tell the watch where this computer is (its LAN address), once:
    adb shell am start -n app.openfit.link/.MainActivity --es host <this computer's IP>
"""
import argparse, os, re, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

SAFE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
ROOT = "./recordings/live"   # replaced from the command line in main()
OTA = "./recordings/ota"     # update packages served to the watch: /ota/version, /ota/link.apk


def target(q):
    s, f = q.get("session", [""])[0], q.get("file", [""])[0]
    if not (SAFE.match(s) and SAFE.match(f)) or ".." in s + f:
        return None
    d = os.path.join(ROOT, s)
    os.makedirs(d, exist_ok=True)
    return os.path.join(d, f)


class H(BaseHTTPRequestHandler):
    def _send(self, code, body=b""):
        self.send_response(code); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)

    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        if u.path.startswith("/ota/"):
            name = os.path.basename(u.path)
            p = os.path.join(OTA, name)
            if not SAFE.match(name) or not os.path.isfile(p): return self._send(404)
            with open(p, "rb") as fh: data = fh.read()
            return self._send(200, data)
        p = target(q) if u.path == "/size" else None
        if not p: return self._send(400)
        self._send(200, str(os.path.getsize(p) if os.path.exists(p) else 0).encode())

    def do_POST(self):
        u = urlparse(self.path); q = parse_qs(u.query)
        p = target(q) if u.path == "/upload" else None
        if not p: return self._send(400)
        n = int(self.headers.get("Content-Length", "0"))
        if n > 4 * 1024 * 1024: return self._send(413)
        body = self.rfile.read(n)
        cur = os.path.getsize(p) if os.path.exists(p) else 0
        if int(q.get("offset", ["-1"])[0]) != cur:
            return self._send(409, str(cur).encode())
        with open(p, "ab") as fh: fh.write(body)
        self._send(200, str(cur + len(body)).encode())

    def log_message(self, fmt, *a):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % a))


def main():
    global ROOT, OTA
    ap = argparse.ArgumentParser(description="Development receiver and OTA server for the watch app.")
    ap.add_argument("--bind", default="0.0.0.0", help="address to listen on (default: all interfaces)")
    ap.add_argument("--port", type=int, default=8765, help="port; the watch app expects 8765")
    ap.add_argument("--root", default="./recordings/live", help="where uploaded recordings are written")
    ap.add_argument("--ota", default="./recordings/ota", help="folder holding 'version' and 'link.apk' for self-update")
    args = ap.parse_args()
    ROOT, OTA = os.path.abspath(os.path.expanduser(args.root)), os.path.abspath(os.path.expanduser(args.ota))
    os.makedirs(ROOT, exist_ok=True)
    print(f"receiving on {args.bind}:{args.port} -> {ROOT} (OTA from {OTA})", flush=True)
    ThreadingHTTPServer((args.bind, args.port), H).serve_forever()


if __name__ == "__main__":
    main()

"""A stand-in for the feed's website: a page that claims to play a video, its sound, and a list of what was said."""
import http.server
import json
import re
import sys
import urllib.parse

SOUND = open(sys.argv[1], "rb").read()
PAGE = b"""<!doctype html><meta name=viewport content="width=device-width"><body style="margin:0;background:#113;color:#fff;font:16px sans-serif">
<div id=v style="width:100vw;height:56vw;background:#284">video</div><script>
let t = 20, playing = true, id = 'aaaaaaaaaaa', at = performance.now()
const say = m => fetch('/said', {method: 'POST', body: JSON.stringify(m)})
const now = () => { const r = v.getBoundingClientRect(); FocusPlayer.postMessage(JSON.stringify({op: 'now', id, title: 'Test video', channel: 'Test channel', t, len: 120, playing, muted: false, rate: 1, a: 16 / 9, float: true, lock: true, x: r.x, y: r.y, w: r.width, h: r.height, next: [{id: 'bbbbbbbbbbb', title: 'Second video', channel: 'Test channel'}]})) }
if (!window.FocusPlayer) say({ev: 'NO BRIDGE'}); else {
  FocusPlayer.onmessage = e => { const m = JSON.parse(e.data); say(m)
    if (m.ev == 'do') playing = m.what == 'play' ? true : m.what == 'pause' ? false : playing
    if (m.ev == 'sound') { playing = m.on ? false : !!m.playing; if (!m.on && m.t) { t = m.t; id = m.id } } now() }
  FocusPlayer.postMessage('{"op":"hello"}'); now()
  setInterval(() => { const n = performance.now(); if (playing) t += (n - at) / 1000; at = n; now() }, 1000)
  setInterval(async () => { for (const c of await (await fetch('/orders')).json()) { if (c.op == 'play') { playing = true; now() } else FocusPlayer.postMessage(JSON.stringify(c)) } }, 400)
}</script>"""
orders, said = [], []


class Site(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send(self, body, kind="application/json", code=200, **more):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for k, v in more.items():
            self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        said.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
        self.send(b"{}")

    def do_GET(self):
        path, _, query = self.path.partition("?")
        if path == "/":
            self.send(PAGE, "text/html")
        elif path == "/orders":
            now, orders[:] = orders[:], []
            self.send(json.dumps(now).encode())
        elif path == "/order":
            orders.append(json.loads(urllib.parse.unquote(query)))
            self.send(b"ok")
        elif path == "/heard":  # what the page was told since the last look
            now, said[:] = said[:], []
            self.send("\n".join(json.dumps(m) for m in now).encode() + b"\n", "text/plain")
        elif re.fullmatch(r"/api/(play/\w+/sound\.m4a|save/\w+/m4a/file)", path):
            m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
            if m:
                a, b = int(m[1]), min(int(m[2] or len(SOUND) - 1), len(SOUND) - 1)
                self.send(SOUND[a:b + 1], "audio/mp4", 206, Content_Range=f"bytes {a}-{b}/{len(SOUND)}", Accept_Ranges="bytes")
            else:
                self.send(SOUND, "audio/mp4", Accept_Ranges="bytes")
        else:
            self.send(b"{}", code=404)


http.server.ThreadingHTTPServer(("0.0.0.0", 8000), Site).serve_forever()

"""A stand-in for the feed's website: a page with a real video in a frame of another address, as YouTube's player is
there, its sound for the app's fallback, and a list of what the app said. site.py VIDEO SOUND"""
import http.server
import json
import re
import sys
import threading
import urllib.parse

FILES = {"video.mp4": open(sys.argv[1], "rb").read(), "sound.m4a": open(sys.argv[2], "rb").read()}
FRAME = b"""<!doctype html><body style="margin:0;background:#000"><video id=v src="/video.mp4" style="width:100%;height:100%" playsinline autoplay></video><script>
let stuck = false
v.onplay = () => { if (stuck) v.pause() }
const say = () => parent.postMessage({ t: v.currentTime, len: v.duration || 0, state: v.ended ? 0 : v.paused ? 2 : 1 }, '*')
v.onplaying = v.onpause = say; setInterval(say, 250)
onmessage = e => { const m = e.data; if (m.what == 'play') v.play(); if (m.what == 'pause') v.pause(); if (m.what == 'seek') v.currentTime = m.t; if (m.what == 'stuck') { stuck = m.on; if (stuck) v.pause() } }
</script>"""
PAGE = b"""<!doctype html><meta name=viewport content="width=device-width"><body style="margin:0;background:#113;color:#fff;font:16px sans-serif">
<div id=p style="width:100vw;height:56vw;background:#284"><iframe id=f allow="autoplay" style="border:0;width:100%;height:100%"></iframe></div><button id=full style="width:100vw;height:30vh">full</button><script>
f.src = location.protocol + '//' + location.hostname + ':8001/frame'
const ids = ['aaaaaaaaaaa', 'bbbbbbbbbbb', 'ccccccccccc'], set = { float: true, lock: true }
let i = 1, t = 0, len = 0, state = -1, last = 0, was
const post = (path, m) => fetch(path, { method: 'POST', body: JSON.stringify(m) })
const YT = 'https://www.youtube-nocookie.com'; let yt = false
const tube = m => f.contentWindow.postMessage(JSON.stringify({ id: 1, channel: 'widget', ...m }), YT)
const cmd = (what, more) => yt ? tube({ event: 'command', func: { play: 'playVideo', pause: 'pauseVideo', seek: 'seekTo' }[what], args: what == 'seek' ? [more.t, true] : [] }) : f.contentWindow.postMessage({ what, ...more }, '*')
const real = () => { yt = true; f.src = YT + '/embed/aircAruvnKk?autoplay=1&enablejsapi=1&playsinline=1&origin=' + encodeURIComponent(location.origin); f.onload = () => { const n = setInterval(() => tube({ event: 'listening' }), 500); setTimeout(() => clearInterval(n), 6000) } }
const item = n => ({ id: ids[n], title: 'Video ' + 'ABC'[n], channel: 'Test channel' })
const now = () => { const r = p.getBoundingClientRect(); last = Date.now(); FocusPlayer.postMessage(JSON.stringify({ op: 'now', ...item(i), t, len, playing: state == 1, muted: false, rate: 1, a: 16 / 9, ...set, x: r.x, y: r.y, w: r.width, h: r.height, prev: ids.slice(0, i).map((x, n) => item(n)), next: ids.slice(i + 1).map((x, n) => item(i + 1 + n)) })) }
const go = n => { i = n; cmd('seek', { t: 0 }); cmd('play'); t = 0; now() }
full.onclick = () => p.requestFullscreen()
if (!window.FocusPlayer) post('/said', { ev: 'NO BRIDGE' }); else {
  FocusPlayer.onmessage = e => { const m = JSON.parse(e.data); post('/said', m)
    if (m.ev == 'do') { if (m.what == 'next') { if (i < 2) go(i + 1) } else if (m.what == 'previous') { if (i) go(i - 1); else cmd('seek', { t: 0 }) } else cmd(m.what, { t: m.t }) }
    if (m.ev == 'sound') { if (m.on) cmd('pause'); else { i = Math.max(0, ids.indexOf(m.id)); cmd('seek', { t: m.t }); cmd(m.playing ? 'play' : 'pause') } } }
  onmessage = e => { if (yt) { let m; try { m = JSON.parse(e.data) } catch { return } const n = m.info || {}; if (n.currentTime != null) t = n.currentTime; if (n.duration) len = n.duration; if (n.playerState != null) state = n.playerState; if (m.event == 'onError' || n.videoData?.errorCode) post('/said', { ev: 'YOUTUBE', m }) } else ({ t, len, state } = e.data); if (state != was || Date.now() - last > 4000) { was = state; now() } }
  setInterval(() => post('/now', { id: ids[i], t, state, hidden: document.hidden, full: !!document.fullscreenElement }), 1000)
  setInterval(async () => { for (const c of await (await fetch('/orders')).json()) { if (c.real) real(); else if (c.set) { Object.assign(set, c.set); now() } else if (c.what) cmd(c.what, c); else FocusPlayer.postMessage(JSON.stringify(c)) } }, 400)
}</script>"""
orders, said, now, asked = [], [], {}, []
refuses = [False]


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
        try:
            self.wfile.write(body)
        except OSError:
            pass

    def do_POST(self):
        message = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/now":
            now.update(message)
        else:
            said.append(message)
        self.send(b"{}")

    def file(self, name, kind):
        data, m = FILES[name], re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if m:
            a, b = int(m[1]), min(int(m[2] or len(data) - 1), len(data) - 1)
            self.send(data[a:b + 1], kind, 206, Content_Range=f"bytes {a}-{b}/{len(data)}", Accept_Ranges="bytes")
        else:
            self.send(data, kind, Accept_Ranges="bytes")

    def do_GET(self):
        path, _, query = self.path.partition("?")
        if path == "/":
            self.send(PAGE, "text/html")
        elif path == "/frame":
            self.send(FRAME, "text/html")
        elif path == "/video.mp4":
            self.file("video.mp4", "video/mp4")
        elif path == "/orders":
            told, orders[:] = orders[:], []
            self.send(json.dumps(told).encode())
        elif path == "/order":
            orders.append(json.loads(urllib.parse.unquote_plus(query)))
            self.send(b"ok")
        elif path == "/now":  # one value of what the page said last: /now?t
            self.send((str(now.get(query)) + "\n").encode(), "text/plain")
        elif path == "/heard":  # what the page was told since the last look
            told, said[:] = said[:], []
            self.send("\n".join(json.dumps(m) for m in told).encode() + b"\n", "text/plain")
        elif path == "/refuse":
            refuses[0] = query == "on"
            self.send(b"ok")
        elif path == "/asked":  # how often the sound was asked for since the last look
            count, asked[:] = len(asked), []
            self.send(f"{count}\n".encode(), "text/plain")
        elif re.fullmatch(r"/api/play/\w+/sound\.m4a", path):
            asked.append(path)
            if refuses[0]:
                self.send(b'{"detail": "YouTube refuses this computer for now."}', code=502)
            else:
                self.file("sound.m4a", "audio/mp4")
        elif re.fullmatch(r"/api/save/\w+/m4a/file", path):
            self.file("sound.m4a", "audio/mp4")
        else:
            self.send(b"{}", code=404)


threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8001), Site).serve_forever, daemon=True).start()
http.server.ThreadingHTTPServer(("0.0.0.0", 8000), Site).serve_forever()

"""YouTubeの音声・動画を保存し、オフラインで再生するローカルアプリ。"""
import argparse, hmac, ipaddress, json, mimetypes, os, queue, re, secrets, shutil
import socket, sys, threading, time, uuid, webbrowser
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlsplit

# 同梱のdeno（YouTubeの解析に必要）をyt-dlpが見つけられるようにする
os.environ["PATH"] = os.path.dirname(sys.executable) + os.pathsep + os.environ.get("PATH", "")
import yt_dlp

ROOT = Path(__file__).resolve().parent
HOSTS = {"youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com"}
VIDEO_ID = re.compile(r"[\w-]{11}")
MEDIA_TYPES = {".m4a": "audio/mp4", ".mp4": "video/mp4", ".mkv": "video/x-matroska",
               ".opus": "audio/ogg", ".mp3": "audio/mpeg"}
FORMATS = {
    # 再エンコードせず、多くの端末で再生できる形式を優先する
    "audio": "bestaudio[ext=m4a]/bestaudio/best",
    "video": "bv*[vcodec^=avc1]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b",
}


class UserError(Exception):
    """そのまま画面に出してよいエラー。"""


class Cancelled(Exception):
    pass


def parse_url(text):
    """URLを ("video", id) または ("playlist", id) に変換する。"""
    text = text.strip()
    if "://" not in text:
        text = "https://" + text
    try:
        u = urlsplit(text)
        host = (u.hostname or "").lower()
    except ValueError:
        raise UserError("URLの形が正しくありません")
    q = parse_qs(u.query)
    parts = [p for p in u.path.split("/") if p]
    vid = None
    if host == "youtu.be" and parts:
        vid = parts[0]
    elif host in HOSTS and parts:
        if parts[0] == "watch":
            vid = q.get("v", [""])[0]
        elif parts[0] in ("shorts", "live", "embed") and len(parts) > 1:
            vid = parts[1]
        elif parts[0] == "playlist":
            pid = q.get("list", [""])[0]
            if re.fullmatch(r"[\w-]{2,}", pid):
                return "playlist", pid
    if vid and VIDEO_ID.fullmatch(vid):
        return "video", vid
    raise UserError("YouTubeの動画か再生リストのURLを貼ってください")


def codespace_host(port):
    """GitHub Codespacesで動いているとき、このポートに割り当てられる公開ホスト名。"""
    name = os.environ.get("CODESPACE_NAME")
    domain = os.environ.get("GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN", "app.github.dev")
    return f"{name}-{port}.{domain}".lower() if name else None


def find_ffmpeg():
    found = shutil.which("ffmpeg")
    if found:
        return found
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


def explain(err):
    """yt-dlpのエラーを、次に何をすればよいか分かる文にする。"""
    s = re.sub(r"\x1b\[[0-9;]*m", "", str(err))
    low = s.lower()
    for keys, msg in (
        (("private video",), "非公開の動画なので保存できません"),
        (("not a bot",), "YouTubeがGitHubからの接続を拒否しました。PC版をお使いください" if codespace_host(0)
         else "YouTubeに一時的に制限されています。時間をおいて試してください"),
        (("confirm your age", "age-restricted"), "年齢制限のある動画は保存できません"),
        (("members-only", "join this channel"), "メンバー限定の動画は保存できません"),
        (("video unavailable", "not available", "has been removed"), "この動画は公開されていないか、削除されています"),
        (("drm",), "コピー保護された動画は保存できません"),
        (("no space left",), "ディスクの空き容量が足りません"),
        (("403", "timed out", "resolve", "unable to connect", "connection", "network"),
         "通信に失敗しました。接続を確認し、続く場合はアプリを再起動してください"),
    ):
        if any(k in low for k in keys):
            return msg
    return s.replace("ERROR: ", "")[:200]


class Library:
    def __init__(self, base):
        self.base = Path(base)
        self.lock = threading.RLock()
        self.index = self.base / "library.json"
        for d in ("audio", "video", "thumbs"):
            (self.base / d).mkdir(parents=True, exist_ok=True)
        shutil.rmtree(self.base / "tmp", ignore_errors=True)
        self.items = {}
        if self.index.exists():
            self.items = json.loads(self.index.read_text("utf-8"))

    def _save(self):
        tmp = self.index.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.items, ensure_ascii=False, indent=1), "utf-8")
        os.replace(tmp, self.index)

    def path(self, key):
        with self.lock:
            it = self.items.get(key)
        p = self.base / it["file"] if it else None
        return p if p and p.is_file() else None

    def list(self):
        with self.lock:
            out = [{k: v for k, v in it.items() if k != "file"} | {"key": key}
                   for key, it in self.items.items() if (self.base / it["file"]).is_file()]
        return sorted(out, key=lambda x: -x["added"])

    def add(self, key, item):
        with self.lock:
            self.items[key] = item
            self._save()

    def delete(self, key):
        with self.lock:
            it = self.items.get(key)
            if not it:
                return
            # Windowsで再生中のファイルは消せないので、先にファイルを消す
            (self.base / it["file"]).unlink(missing_ok=True)
            del self.items[key]
            self._save()
            if not any(i["id"] == it["id"] for i in self.items.values()):
                (self.base / "thumbs" / f"{it['id']}.jpg").unlink(missing_ok=True)


class Downloader:
    def __init__(self, library, ydl_factory=yt_dlp.YoutubeDL):
        self.lib, self.ydl = library, ydl_factory
        self.jobs, self.lock, self.q = {}, threading.RLock(), queue.Queue()
        threading.Thread(target=self._work, daemon=True).start()

    def add(self, url, kind):
        if kind not in FORMATS:
            raise UserError("保存形式が正しくありません")
        typ, ident = parse_url(url)
        self._enqueue(typ, ident, kind, ident if typ == "video" else "再生リスト")

    def _enqueue(self, typ, ident, kind, title, quiet=False):
        with self.lock:
            dup = any(j["type"] == typ and j["id"] == ident and j["kind"] == kind and
                      j["state"] in ("wait", "run") for j in self.jobs.values())
            if dup or (typ == "video" and self.lib.path(f"{kind}-{ident}")):
                if quiet:
                    return
                raise UserError("すでに追加中です" if dup else "すでに保存されています")
            jid = uuid.uuid4().hex
            self.jobs[jid] = dict(type=typ, id=ident, kind=kind, title=title,
                                  state="wait", progress=None, error=None, cancel=False)
        self.q.put(jid)

    def list(self):
        with self.lock:
            return [{k: j[k] for k in ("type", "kind", "title", "state", "progress", "error")} | {"key": i}
                    for i, j in self.jobs.items()]

    def cancel(self, jid):
        with self.lock:
            j = self.jobs.get(jid)
            if j and j["state"] == "run":
                j["cancel"] = True
            else:
                self.jobs.pop(jid, None)

    def retry(self, jid):
        with self.lock:
            j = self.jobs.get(jid)
            if j and j["state"] == "error":
                j.update(state="wait", error=None, progress=None)
                self.q.put(jid)

    def _work(self):
        while True:
            jid = self.q.get()
            with self.lock:
                j = self.jobs.get(jid)
                if not j or j["state"] != "wait":
                    continue
                j["state"] = "run"
            try:
                (self._playlist if j["type"] == "playlist" else self._video)(jid, j)
                with self.lock:
                    self.jobs.pop(jid, None)
            except Exception as e:
                with self.lock:
                    if j["cancel"]:
                        self.jobs.pop(jid, None)
                    else:
                        print("保存に失敗:", j["id"], e, file=sys.stderr)
                        j.update(state="error", error=str(e) if isinstance(e, UserError) else explain(e))

    def _playlist(self, jid, j):
        opts = dict(quiet=True, extract_flat="in_playlist", noprogress=True)
        with self.ydl(opts) as y:
            info = y.extract_info(f"https://www.youtube.com/playlist?list={j['id']}", download=False)
        if j["cancel"]:
            raise Cancelled
        entries = [e for e in info.get("entries") or [] if e and VIDEO_ID.fullmatch(e.get("id") or "")]
        if not entries:
            raise UserError("再生リストに保存できる動画がありません")
        for e in entries:
            self._enqueue("video", e["id"], j["kind"], e.get("title") or e["id"], quiet=True)

    def _video(self, jid, j):
        kind, vid = j["kind"], j["id"]
        tmp = self.lib.base / "tmp" / jid

        def hook(d):
            if j["cancel"]:
                raise Cancelled
            total = d.get("total_bytes") or d.get("total_bytes_estimate")
            if d["status"] == "downloading" and total:
                j["progress"] = min(100, round(100 * d.get("downloaded_bytes", 0) / total))

        opts = dict(quiet=True, noprogress=True, noplaylist=True, retries=3, fragment_retries=3,
                    socket_timeout=20, format=FORMATS[kind], merge_output_format="mp4/mkv",
                    paths={"home": str(self.lib.base / kind), "temp": str(tmp)},
                    outtmpl="%(title).80B [%(id)s].%(ext)s", windowsfilenames=True,
                    progress_hooks=[hook],
                    postprocessors=[{"key": "FFmpegMetadata", "add_metadata": True, "add_chapters": False}])
        ff = find_ffmpeg()
        if ff:
            opts["ffmpeg_location"] = ff
        try:
            with self.ydl(opts) as y:
                url = f"https://www.youtube.com/watch?v={vid}"
                info = y.extract_info(url, download=False)
                if info.get("live_status") in ("is_live", "is_upcoming"):
                    raise UserError("配信中・配信前の動画は、終了してから保存してください")
                j["title"] = info.get("title") or vid
                if j["cancel"]:
                    raise Cancelled
                info = y.process_ie_result(info, download=True)
                path = Path(info["requested_downloads"][0]["filepath"])
                if j["cancel"]:
                    path.unlink(missing_ok=True)
                    raise Cancelled
                try:
                    data = y.urlopen(f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg").read()
                    (self.lib.base / "thumbs" / f"{vid}.jpg").write_bytes(data)
                except Exception as e:
                    print("サムネイルを取得できません:", vid, e, file=sys.stderr)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        self.lib.add(f"{kind}-{vid}", dict(
            id=vid, kind=kind, title=info.get("title") or vid,
            channel=info.get("channel") or info.get("uploader") or "",
            duration=info.get("duration") or 0, size=path.stat().st_size, added=time.time(),
            ext=path.suffix, file=path.relative_to(self.lib.base).as_posix()))


def parse_range(header, size):
    """Rangeヘッダを (開始, 終了) に。無視すべきならNone、範囲外ならFalse。"""
    m = re.fullmatch(r"bytes=(\d*)-(\d*)", header or "")
    if not m or m.groups() == ("", ""):
        return None
    a, b = m.groups()
    if a:
        start, end = int(a), min(int(b) if b else size - 1, size - 1)
    else:
        start, end = max(0, size - int(b)), size - 1
    return (start, end) if start <= end else False


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send(self, code, body=b"", ctype="application/json; charset=utf-8", **headers):
        if not isinstance(body, bytes):
            body = json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")
        for k, v in headers.items():
            self.send_header(k.replace("_", "-"), v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def allowed(self, query):
        """他サイトからの操作と、合言葉を知らない端末からのアクセスを防ぐ。"""
        try:
            host = urlsplit("//" + self.headers.get("Host", "")).hostname or ""
            if host not in ("localhost", codespace_host(self.server.server_port)):
                ipaddress.ip_address(host)  # 任意のドメイン名でのアクセスは拒否
        except ValueError:
            return False
        if ipaddress.ip_address(self.client_address[0]).is_loopback:
            return True
        c = SimpleCookie(self.headers.get("Cookie", "")).get("key")
        given = query.get("key", [c.value if c else ""])[0]
        return bool(self.server.key) and hmac.compare_digest(given.encode(), self.server.key.encode())

    def do_GET(self):
        u = urlsplit(self.path)
        q = parse_qs(u.query)
        if not self.allowed(q):
            return self.send(403, "PCの画面に表示されたURLを、末尾まで正しく開いてください".encode(),
                             "text/plain; charset=utf-8")
        lib = self.server.library
        if u.path == "/":
            extra = {}
            if "key" in q:
                extra["Set_Cookie"] = f"key={self.server.key}; Path=/; HttpOnly; SameSite=Strict; Max-Age=31536000"
            return self.send(200, (ROOT / "static/index.html").read_bytes(), "text/html; charset=utf-8", **extra)
        if u.path == "/api/state":
            return self.send(200, {"items": lib.list(), "jobs": self.server.downloader.list()})
        m = re.fullmatch(r"/thumb/([\w-]{11})", u.path)
        if m:
            p = lib.base / "thumbs" / f"{m[1]}.jpg"
            return self.send(200, p.read_bytes(), "image/jpeg") if p.is_file() else self.send(404)
        m = re.fullmatch(r"/media/((?:audio|video)-[\w-]{11})", u.path)
        if m:
            p = lib.path(m[1])
            return self.media(p, "save" in q) if p else self.send(404)
        self.send(404)

    do_HEAD = do_GET

    def media(self, path, save):
        size = path.stat().st_size
        rng = parse_range(self.headers.get("Range"), size)
        if rng is False:
            return self.send(416, Content_Range=f"bytes */{size}")
        start, end = rng or (0, size - 1)
        ctype = MEDIA_TYPES.get(path.suffix) or mimetypes.guess_type(path.name)[0] or "application/octet-stream"
        self.send_response(206 if rng else 200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Accept-Ranges", "bytes")
        if rng:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        if save:
            self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + quote(path.name))
        self.end_headers()
        if self.command == "HEAD":
            return
        left = end - start + 1
        try:
            with path.open("rb") as f:
                f.seek(start)
                while left > 0 and (chunk := f.read(min(262144, left))):
                    self.wfile.write(chunk)
                    left -= len(chunk)
        except ConnectionError:  # シークや曲送りで、ブラウザが途中で切る
            self.close_connection = True

    def do_POST(self):
        self.close_connection = True
        # 独自ヘッダは他サイトのページからは付けられない
        if not self.allowed({}) or self.headers.get("X-App") != "1":
            return self.send(403, {"error": "許可されていない操作です"})
        try:
            n = int(self.headers.get("Content-Length", 0))
            if not 0 <= n <= 65536:
                raise ValueError
            d = json.loads(self.rfile.read(n))
            dl, key = self.server.downloader, str(d.get("key", ""))
            if self.path == "/api/add":
                dl.add(str(d.get("url", "")), d.get("kind"))
            elif self.path == "/api/cancel":
                dl.cancel(key)
            elif self.path == "/api/retry":
                dl.retry(key)
            elif self.path == "/api/delete":
                self.server.library.delete(key)
            else:
                return self.send(404, {"error": "見つかりません"})
        except UserError as e:
            return self.send(400, {"error": str(e)})
        except (ValueError, AttributeError, TypeError):
            return self.send(400, {"error": "送信内容が正しくありません"})
        except OSError:
            return self.send(409, {"error": "ファイルを操作できません。再生を止めてから試してください"})
        self.send(200, {"ok": True})


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = os.name != "nt"

    def __init__(self, addr, library, downloader, key=None):
        super().__init__(addr, Handler)
        self.library, self.downloader, self.key = library, downloader, key


def lan_ip():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.connect(("192.0.2.1", 9))  # 実際には何も送信しない
            return s.getsockname()[0]
        except OSError:
            return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--lan", action="store_true", help="同じWi-Fiのスマホからも使えるようにする")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--library", default=str(Path.home() / "YT-Offline"))
    ap.add_argument("--no-browser", action="store_true")
    a = ap.parse_args()
    cloud = codespace_host(a.port)
    url = f"https://{cloud}/" if cloud else f"http://127.0.0.1:{a.port}/"
    base = Path(a.library)
    key = None
    if a.lan:
        base.mkdir(parents=True, exist_ok=True)
        kf = base / "phone-key.txt"
        if not kf.exists():
            kf.write_text(secrets.token_hex(5))
        key = kf.read_text().strip()
    try:
        # ポートを先に確保し、二重起動で保存中のファイルを壊さないようにする
        srv = Server(("0.0.0.0" if a.lan else "127.0.0.1", a.port), None, None, key)
    except OSError:
        print(f"ポート{a.port}は使用中です。すでに起動している場合は {url} を開いてください。")
        sys.exit(1)
    srv.library = Library(base)
    srv.downloader = Downloader(srv.library)
    print(f"\n  起動しました: {url}\n  保存先: {base}")
    if a.lan:
        ip = lan_ip()
        print(f"  スマホで開くURL: http://{ip}:{a.port}/?key={key}" if ip else "  Wi-Fiに接続されていません")
    print("  終了するには、この画面を閉じてください。\n", flush=True)
    if not a.no_browser:
        webbrowser.open(url)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

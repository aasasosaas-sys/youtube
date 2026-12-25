import http.client, json, os, subprocess, sys, tempfile, threading, time, unittest
from pathlib import Path
from unittest import mock
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app
import yt_dlp

VID = "jNQXAC9IVRw"


def factory(base):
    """YouTubeの代わりにローカルのファイルを返す。取得・結合・タグ付けは本物のyt-dlpが行う。"""
    class Fake(yt_dlp.YoutubeDL):
        def __init__(self, opts):
            super().__init__(opts | {"enable_file_urls": True})

        def urlopen(self, req):
            if isinstance(req, str) and "ytimg" in req:
                raise OSError("offline")
            return super().urlopen(req)

        def extract_info(self, url, download=True, **k):
            if "playlist" in url:
                return {"entries": [{"id": VID, "title": "a"}, {"id": "B" * 11, "title": "b"}, None]}
            f = lambda n, **k: dict(format_id=n, url=(base / n).as_uri(), protocol="file", **k)
            return dict(_type="video", id=url[-11:], title="テスト/曲: <b>1</b>", channel="ch", duration=3,
                        extractor="youtube", extractor_key="Youtube", webpage_url=url, formats=[
                            f("a.m4a", ext="m4a", vcodec="none", acodec="mp4a.40.2", container="m4a_dash"),
                            f("v.mp4", ext="mp4", vcodec="avc1.42", acodec="none", height=90)])
    return Fake


class Unit(unittest.TestCase):
    def test_urls(self):
        for u in (f"https://www.youtube.com/watch?v={VID}&list=PLabc", f"youtu.be/{VID}?si=x",
                  f"https://youtube.com/shorts/{VID}", f" https://music.youtube.com/watch?v={VID} "):
            self.assertEqual(app.parse_url(u), ("video", VID))
        self.assertEqual(app.parse_url("https://www.youtube.com/playlist?list=PL-1"), ("playlist", "PL-1"))
        for u in ("", "file:///etc/passwd", f"https://evil.com/watch?v={VID}", "https://www.youtube.com/",
                  f"https://youtube.com.evil.com/watch?v={VID}", "https://www.youtube.com/watch?v=../../x", "http://[x"):
            with self.assertRaises(app.UserError):
                app.parse_url(u)

    def test_range(self):
        r = app.parse_range
        self.assertEqual(r("bytes=0-", 10), (0, 9))
        self.assertEqual(r("bytes=2-50", 10), (2, 9))
        self.assertEqual(r("bytes=-3", 10), (7, 9))
        self.assertIsNone(r(None, 10))
        self.assertIs(r("bytes=10-", 10), False)


class EndToEnd(unittest.TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory()
        self.addCleanup(self.t.cleanup)
        b = Path(self.t.name)
        ff = [app.find_ffmpeg(), "-loglevel", "error", "-f", "lavfi", "-i"]
        subprocess.run([*ff, "sine=duration=3", b / "a.m4a"], check=True)
        subprocess.run([*ff, "testsrc=duration=3:size=160x90", "-pix_fmt", "yuv420p", b / "v.mp4"], check=True)
        self.lib = app.Library(b / "lib")
        self.srv = app.Server(("127.0.0.1", 0), self.lib, app.Downloader(self.lib, factory(b)))
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.addCleanup(self.srv.server_close)
        self.addCleanup(self.srv.shutdown)

    def req(self, method, path, data=None, **h):
        c = http.client.HTTPConnection("127.0.0.1", self.srv.server_port, timeout=10)
        c.request(method, path, json.dumps(data) if data else None, {"X-App": "1"} | h)
        r = c.getresponse()
        out = r.status, r.read(), r.headers
        c.close()
        return out

    def wait(self):
        for _ in range(200):
            s = json.loads(self.req("GET", "/api/state")[1])
            if not any(j["state"] in ("wait", "run") for j in s["jobs"]):
                return s
            time.sleep(.05)
        self.fail("timeout")

    def add(self, url, kind):
        return self.req("POST", "/api/add", {"url": url, "kind": kind})[0]

    def test_download_play_delete(self):
        for kind in ("audio", "video"):
            self.assertEqual(self.add(f"https://youtu.be/{VID}", kind), 200)
        s = self.wait()
        self.assertEqual(s["jobs"], [])
        self.assertEqual({i["ext"] for i in s["items"]}, {".m4a", ".mp4"})
        self.assertEqual(self.add(f"https://youtu.be/{VID}", "audio"), 400)
        probe = subprocess.run([app.find_ffmpeg(), "-i", self.lib.path(f"video-{VID}")],
                               capture_output=True, text=True, encoding="utf-8").stderr
        self.assertIn("Video: h264", probe)
        self.assertIn("Audio: aac", probe)
        st, body, h = self.req("GET", f"/media/audio-{VID}", Range="bytes=4-7")
        self.assertEqual((st, body), (206, b"ftyp"))
        self.assertEqual(self.req("GET", f"/media/audio-{VID}", Range="bytes=99999999-")[0], 416)
        self.assertIn("attachment", self.req("GET", f"/media/audio-{VID}?save=1")[2]["Content-Disposition"])
        self.assertEqual(len(app.Library(self.lib.base).list()), 2)  # 再起動しても残る
        self.assertEqual(self.req("POST", "/api/delete", {"key": f"audio-{VID}"})[0], 200)
        self.assertEqual(list((self.lib.base / "audio").iterdir()), [])
        self.assertEqual(self.req("GET", f"/media/audio-{VID}")[0], 404)

    def test_playlist(self):
        self.assertEqual(self.add("https://www.youtube.com/playlist?list=PL12", "audio"), 200)
        self.assertEqual(len(self.wait()["items"]), 2)

    def test_access(self):
        self.assertEqual(self.req("GET", "/", Host="evil.com")[0], 403)
        self.assertEqual(self.req("POST", "/api/delete", {"key": "x"}, **{"X-App": ""})[0], 403)
        self.assertEqual(self.req("GET", "/media/../app.py")[0], 404)
        self.assertEqual(self.req("POST", "/api/add", [1])[0], 400)

    def test_codespaces(self):
        host = f"my-space-{self.srv.server_port}.app.github.dev"
        self.assertEqual(self.req("GET", "/", Host=host)[0], 403)
        with mock.patch.dict(os.environ, CODESPACE_NAME="my-space"):
            self.assertEqual(self.req("GET", "/", Host=host)[0], 200)
            self.assertEqual(self.req("GET", "/", Host="other-1.app.github.dev")[0], 403)
            self.assertIn("PC版", app.explain("Sign in to confirm you're not a bot"))


if __name__ == "__main__":
    unittest.main()

"""初回は必要な部品を入れ、以後は週1回だけ更新を確認してからアプリを起動する。"""
import os, socket, subprocess, sys, time, venv
from pathlib import Path

if sys.version_info < (3, 10):
    sys.exit("Python 3.10以上が必要です。https://www.python.org/downloads/ から入れてください。")

root = Path(__file__).resolve().parent
env = root / ".venv"
py = env / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
stamp = env / "updated"


def online():
    if os.environ.get("HTTPS_PROXY"):
        return True
    try:
        socket.create_connection(("pypi.org", 443), 3).close()
        return True
    except OSError:
        return False


first = not stamp.exists()
if first or time.time() - stamp.stat().st_mtime > 7 * 86400:
    if online():
        print("初回の準備をしています（数分かかることがあります）..." if first else "更新を確認しています...", flush=True)
        if not py.exists():
            venv.create(env, with_pip=True)
        r = subprocess.run([str(py), "-m", "pip", "install", "-q", "--disable-pip-version-check", "-U",
                            "-r", str(root / "requirements.txt")])
        if r.returncode == 0:
            stamp.touch()
        elif first:
            sys.exit("準備に失敗しました。通信を確認して、もう一度起動してください。")
    elif first:
        sys.exit("初回だけインターネット接続が必要です。")

if "--setup" in sys.argv:
    sys.exit()

try:
    sys.exit(subprocess.call([str(py), str(root / "app.py"), *sys.argv[1:]]))
except KeyboardInterrupt:
    pass

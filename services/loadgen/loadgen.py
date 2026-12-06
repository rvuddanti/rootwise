"""Steady synthetic traffic against the checkout service (stdlib only)."""
import os
import threading
import time
import urllib.error
import urllib.request

TARGET = os.environ.get("TARGET_URL", "http://checkout:8080/api/checkout")
RPS = float(os.environ.get("RPS", "8"))
WORKERS = 16

stats = {"ok": 0, "err": 0}
lock = threading.Lock()
tokens = threading.Semaphore(0)


def worker() -> None:
    while True:
        tokens.acquire()
        req = urllib.request.Request(TARGET, method="POST", data=b"{}", headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                resp.read()
            key = "ok"
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            key = "err"
        with lock:
            stats[key] += 1


def main() -> None:
    for _ in range(WORKERS):
        threading.Thread(target=worker, daemon=True).start()
    interval = 1.0 / RPS
    last_report = time.monotonic()
    while True:
        tokens.release()
        time.sleep(interval)
        if time.monotonic() - last_report > 30:
            with lock:
                print(f"loadgen: ok={stats['ok']} err={stats['err']} (last 30s)", flush=True)
                stats["ok"] = stats["err"] = 0
            last_report = time.monotonic()


if __name__ == "__main__":
    main()

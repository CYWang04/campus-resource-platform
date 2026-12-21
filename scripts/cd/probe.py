"""Exercise only the gateway, login and authenticated version routes. No test fixtures."""
import json
import urllib.request
from pathlib import Path
import sys
import time


def probe(port, sha, password):
    base = f"http://127.0.0.1:{port}"
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(path, data=None, token=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        req = urllib.request.Request(base + path,
                                     None if data is None else json.dumps(data).encode(), headers)
        with client.open(req, timeout=8) as response:
            return response.read()

    def api(*args, **kwargs):
        return json.loads(request(*args, **kwargs))["data"]

    if request("/build-sha.txt").decode().strip() != sha or b'id="app"' not in request("/"):
        raise ValueError("Web revision or entry page is incorrect")
    token = api("/api/v1/auth/login", {"username": "student", "password": password})["token"]
    try:
        for name in ("m1", "m2", "m3"):
            result = api(f"/api/v1/system/{name}/version", token=token)
            if result["service"] != name or result["buildSha"] != sha:
                raise ValueError(name + " revision mismatch")
    finally:
        api("/api/v1/auth/logout", {}, token)


def verify(port, sha, password):
    for retry in range(12):
        try:
            probe(port, sha, password)
            print(f"Verified web/m1/m2/m3 at {sha}")
            return
        except (OSError, KeyError, ValueError):
            if retry == 11:
                raise
            time.sleep(3)


if __name__ == "__main__":
    env = dict(line.split("=", 1) for line in Path(".env").read_text().splitlines() if "=" in line)
    verify(8080, sys.argv[1], env["DEMO_PASSWORD"])

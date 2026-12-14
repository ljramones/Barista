"""Run the packaged B1/B2 checks while the caller holds the shared GPU lock."""
from contextlib import contextmanager
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import zipfile

def run_service_checks(archive, model, profile, direct, output):
    expected = dict(re.findall(r"(output_token_sha256|text_hex|finish|input|output)=([^\s]*)", direct))
    # All model mutations target a fresh store. The original GGUF remains read-only.
    with tempfile.TemporaryDirectory(prefix="barista-gate-") as work:
        root = Path(work)
        with zipfile.ZipFile(archive) as z:
            z.extractall(root)
        launch, = root.glob("barista-*/bin/barista")
        launch.chmod(0o755)
        store = root / "store"
        env = dict(os.environ, BARISTA_HOME=str(store), BARISTA_MEASURED_PROFILE=str(profile.resolve()),
                   BARISTA_PORT="0")
        def cli(*args, prompt=None):
            p = subprocess.run([str(launch), *args], input=prompt, env=env, capture_output=True, text=True, timeout=360)
            if p.returncode:
                raise RuntimeError(f"CLI {args[0]} exited {p.returncode}: {p.stderr}")
            return json.loads(p.stdout)
        @contextmanager
        def server():
            with (output / "service.log").open("a") as log:
                p = subprocess.Popen([launch, "serve"], env=env, stdout=log, stderr=log)
                try:
                    for _ in range(200):
                        if p.poll() is not None:
                            raise RuntimeError(f"Server exited {p.returncode}; see service.log")
                        if (store / "discovery.json").exists():
                            break
                        time.sleep(0.05)
                    else:
                        raise RuntimeError("Service did not publish discovery")
                    yield
                finally:
                    if p.poll() is None:
                        p.terminate()
                        try: p.wait(timeout=15)
                        except subprocess.TimeoutExpired:
                            p.kill()
                            p.wait()
                            raise RuntimeError("Service failed graceful shutdown")
        def http(method, route, payload=None, token="inference"):
            port = json.loads((store / "discovery.json").read_text())["port"]
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=180)
            key = (store / (token + ".token")).read_text()
            try:
                conn.request(method, route, body=json.dumps(payload) if payload is not None else None,
                             headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"})
                r = conn.getresponse()
                return r.status, json.loads(r.read())
            finally:
                conn.close()
        def require(ok, message):
            if not ok: raise RuntimeError(message)
        with server():
            rev = cli("import", str(model.resolve()), "--as", "local-8b")
            require(rev["profile"]["digest"] == "667b0c1932bc6ffc593ed1d03f895bf2dc8dc6df21db3042284a6f4416b06a29", "Wrong installed digest")
            broken = root / "broken.gguf"
            broken.write_bytes(b"incomplete")
            rejected = subprocess.run([launch, "import", broken, "--as", "local-8b"], env=env, capture_output=True)
            require(rejected.returncode == 4 and cli("list") == [rev], "Failed replacement changed catalog")
        with server():
            require(cli("list") == [rev], "Revision lost on restart")
            prompt = "The largest planet is"
            def match(result):
                choice = result["choices"][0]
                require(result["barista"]["output_token_sha256"] == expected["output_token_sha256"], "Raw token digest mismatch")
                require(choice["text"].encode().hex() == expected["text_hex"], "Decoded text mismatch")
                require(choice["finish_reason"] == expected["finish"], "Finish reason mismatch")
                require(result["usage"]["prompt_tokens"] == int(expected["input"]), "Input count mismatch")
                require(result["usage"]["completion_tokens"] == int(expected["output"]), "Output count mismatch")
            for _ in range(2):
                match(cli("run", "local-8b", "--raw", "--seed", "401", "--json", prompt=prompt))
            status = cli("ps")
            require(status["model_loads"] == 1 and status["sessions"] == 2, "Expected one load and two sessions")
            code, result = http("POST", "/v1/completions", {"model":"local-8b", "prompt":prompt, "seed":401})
            require(code == 200, "Independent wire request failed")
            match(result)
            require(http("GET", "/barista/v1/status")[0] == 403, "Inference token obtained operator data")
            cli("stop", "local-8b")
            require(cli("ps")["resident"] == "" and cli("list") == [rev], "Unload lost installation")
            cli("rm", "local-8b", "--yes")
            require(cli("list") == [], "Remove failed")
            evidence = {"cli_runs":2,"http_runs":1,"model_loads_before_http":1,"sessions_before_http":2,
                        "token_sha256":expected["output_token_sha256"],"offline_restart":True,"unloaded":True}
            (output / "service.json").write_text(json.dumps(evidence, indent=2) + "\n")

#!/usr/bin/env python3
"""Run the 0.2.0 direct reference under the existing Dynamis hardware lock."""
import argparse
import fcntl
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("model", type=Path)
parser.add_argument("--output", type=Path, default=root / "target" / "qualification")
parser.add_argument("--fixtures", type=Path, help="Also run the four frozen logit comparisons")
parser.add_argument("--package", type=Path, help="Also run B1/B2 with this distribution in a disposable store")
args = parser.parse_args()
args.output.mkdir(exist_ok=True, parents=True)
if not (root / "server/target/dependency/expresso-inference-0.2.0.jar").is_file():
    sys.exit("Build with ./mvnw -Pengine clean verify first")
# Use the same shared inode and read-only locking convention as ExpressoInference.
name = "/tmp/dynamis-gpu-benchmark.lock"
try:
    fd = os.open(name, os.O_RDONLY | os.O_CREAT | os.O_EXCL, 0o444)
    os.fchmod(fd, 0o444)
except FileExistsError:
    fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW)
with os.fdopen(fd, "rb") as lock:
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        sys.exit("Hardware gate pending: shared GPU benchmark lock is held")
    cpu = subprocess.run(["sysctl", "-n", "machdep.cpu.brand_string"], capture_output=True, text=True)
    if cpu.stdout.strip() != "Apple M4 Max":
        sys.exit("Hardware gate pending: cannot verify Apple M4 Max on this host")
    runtime = root / "server/target/dependency"
    for line in (root / "scripts/engine-jars.sha256").read_text().splitlines():
        digest, name = line.split()
        if hashlib.sha256((runtime / name).read_bytes()).hexdigest() != digest:
            sys.exit(f"Runtime digest mismatch: {name}")
    receipt = args.output / "direct.txt"
    cmd = ["/usr/bin/time", "-l", "java", "--enable-native-access=ALL-UNNAMED",
           "-cp", str(root / "server/target/dependency/*"),
           "org.dynamisengine.barista.expresso.metal.DirectReference", str(args.model.resolve())]
    with receipt.open("w") as log:
        run = subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT)
    output = receipt.read_text()
    if run.returncode or "model_close=confirmed" not in output:
        sys.exit(f"Direct reference failed. See {receipt}")
    peak = re.search(r"^\s*(\d+)\s+peak memory footprint", output, re.M)
    if not peak or int(peak[1]) <= 0:
        sys.exit("Direct run complete; host peak footprint measurement missing")
    # Reserve twice the measured process footprint for this exact single-session profile.
    profile = args.output / "model.properties"
    tmp = profile.with_suffix(".tmp")
    tmp.write_text("revision=metal-0.2.0-default-4224-v1\n"
                   "model=667b0c1932bc6ffc593ed1d03f895bf2dc8dc6df21db3042284a6f4416b06a29\n"
                   "engine=1e703485cf0001939cbd1ec0ff14105327410433cddeffbe2a0dcb3d0b50454d\n"
                   f"peakBytes={2 * int(peak[1])}\n")
    tmp.replace(profile)
    print(f"Reference passed. Evidence {receipt}. Measured profile {profile}.")

    if args.fixtures:
        fixtures = args.fixtures.resolve()
        for line in (root / "scripts/frozen-captures.sha256").read_text().splitlines():
            digest, name = line.split()
            if hashlib.sha256((fixtures / name).read_bytes()).hexdigest() != digest:
                sys.exit(f"Frozen input digest mismatch: {name}")
        classes = args.output / "capture-classes"
        classes.mkdir(exist_ok=True)
        subprocess.run(["javac", "-cp", str(runtime / "*"), "-d", str(classes),
                        root / "scripts/qualification/FrozenCaptures.java"], check=True)
        with (args.output / "frozen-captures.txt").open("w") as results:
            subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", f"{classes}:{runtime}/*",
                            "org.dynamisengine.barista.expresso.metal.FrozenCaptures", args.model, fixtures],
                           stdout=results, stderr=subprocess.STDOUT, check=True)
    if args.package:
        from qualification.service_check import run_service_checks
        run_service_checks(args.package, args.model, profile, output, args.output)

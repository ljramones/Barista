#!/usr/bin/env python3
"""Package a clean engine-profile reactor build. Verify the server and client inputs."""
import hashlib
from pathlib import Path
import sys
import zipfile
from xml.etree import ElementTree

root = Path(__file__).resolve().parents[1]
version = ElementTree.parse(root / "pom.xml").getroot().find("{*}version").text
name = f"barista-{version}"
target = root / "target"
target.mkdir(exist_ok=True)
archive = target / (name + ".zip")
files = {"bin/barista": root / "bin/barista", "README.md": root / "docs/cli.md",
         "docs/engine-compatibility.md": root / "docs/engine-compatibility.md",
         "docs/qualification.md": root / "docs/gates/B4.md",
         "docs/admission.md": root / "docs/gates/B9.md"}
for module in ["cli", "server"]:
    folder = root / module / "target"
    jars = list((folder / "dependency").glob("*.jar")) + [folder / f"{module}-{version}.jar"]
    if not all(jar.is_file() for jar in jars):
        sys.exit(f"Missing {module} build. Run ./mvnw -Pengine clean verify")
    for jar in jars:
        files[f"lib/{module}/{jar.name}"] = jar
        with zipfile.ZipFile(jar) as z:
            names = z.namelist()
            if any("ScriptedEngine" in n or n.endswith(".gguf") for n in names):
                sys.exit(f"Unexpected test fixture in {jar.name}")
            if module == "cli" and any(n.startswith(("org/dynamisengine/nn/", "org/dynamisengine/gpu/", "javafx/",
                    "org/dynamisengine/barista/server/", "org/dynamisengine/barista/expresso/", "org/dynamisengine/cupping/")) for n in names):
                sys.exit(f"Unexpected CLI dependency {jar.name}")
for manifest in ("engine-jars.sha256", "cupping-jars.sha256"):
    for line in (root / "scripts" / manifest).read_text().splitlines():
        digest, filename = line.split()
        jar = files.get("lib/server/" + filename)
        if jar is None or hashlib.sha256(jar.read_bytes()).hexdigest() != digest:
            sys.exit(f"Missing or unexpected server dependency: {filename}")
with zipfile.ZipFile(files[f"lib/server/expresso-{version}.jar"]) as jar:
    if "org/dynamisengine/barista/expresso/metal/MetalEngine.class" not in jar.namelist():
        sys.exit("Missing real engine adapter")
tmp = archive.with_suffix(".tmp")
with zipfile.ZipFile(tmp, "w") as z:
    for dest, source in sorted(files.items()):
        info = zipfile.ZipInfo(name + "/" + dest, (2026, 12, 14, 0, 0, 0))
        info.create_system = 3
        info.external_attr = (0o100755 if dest == "bin/barista" else 0o100644) << 16
        contents = source.read_bytes()
        if dest == "README.md":
            contents = contents.replace(b"](engine-compatibility.md)", b"](docs/engine-compatibility.md)")
            contents = contents.replace(b"](gates/B9.md)", b"](docs/admission.md)")
        z.writestr(info, contents, compress_type=zipfile.ZIP_DEFLATED)
tmp.replace(archive)
digest = hashlib.sha256(archive.read_bytes()).hexdigest()
archive.with_suffix(".zip.sha256").write_text(f"{digest}  {archive.name}\n")
print(f"{digest}  {archive}")

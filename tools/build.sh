#!/usr/bin/env bash
# Offline only. Use an explicit input list so unrelated private files stay out of the APK.
set -eu
cd "$(dirname "$0")/.."
exec python3 - "$@" <<'PY'
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

args = argparse.ArgumentParser(prog="tools/build.sh", description="Check offline inputs or build an unsigned A1 APK.")
args.add_argument("--check", action="store_true", help="report missing inputs without building")
check = args.parse_args().check
src = Path("implementation")
private = Path("private")
errors = []

def require(p):
    if not p.is_file() or not p.stat().st_size:
        errors.append(f"missing or empty: {p}")
        return False
    return True

sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
if not sdk:
    errors.append("set ANDROID_SDK_ROOT or ANDROID_HOME")
else:
    platform = Path(sdk) / "platforms/android-31/android.jar"
    bt = Path(sdk) / "build-tools" / os.environ.get("BUILD_TOOLS_VERSION", "31.0.0")
    require(platform)
    for name in ("aapt", "d8", "zipalign"):
        if not (bt / name).is_file() or not os.access(bt / name, os.X_OK):
            errors.append(f"missing executable: {bt / name}")
for tool in ("java", "javac"):
    if shutil.which(tool) is None:
        errors.append("not on PATH: " + tool)

manifest = src / "AndroidManifest.xml"
require(manifest)
for name in ("MainActivity", "WakeService", "BootReceiver", "CmdReceiver"):
    require(src / (name + ".java"))
sources = sorted(src.glob("*.java"))
for name in ("vauc/JniClient.java", "vkey/JniClient_keylis.java"):
    p = src / "iflytek" / name
    require(p)
    sources.append(p)

jars = []
for name, digest in {
    "concentus-1.0.2.jar": "3584da8a1ac7e0814a03ce3c1b1e70250bf7b07668bc39eea1048796d6471ce3",
    "okhttp-3.12.13.jar": "508234e024ef7e270ab1a6d5b356f5b98e786511239ca986d684fd1e2cf7bc82",
    "okio-1.15.0.jar": "693fa319a7e8843300602b204023b7674f106ebcb577f2dd5807212b66118bd2",
}.items():
    p = private / "deps" / name
    if require(p) and hashlib.sha256(p.read_bytes()).hexdigest() != digest:
        errors.append(f"SHA-256 mismatch: {p}")
    jars.append(p)

pkg = "com/k2fsa/sherpa/onnx"
bindings = sorted((private / "src" / pkg).glob("*.java"))
sherpa = private / "deps/sherpa-onnx.jar"
required = {"FeatureConfig", "KeywordSpotter", "KeywordSpotterConfig", "KeywordSpotterResult",
            "OnlineModelConfig", "OnlineStream", "OnlineTransducerModelConfig"}
if bindings and sherpa.exists():
    errors.append("supply only one Sherpa binding: Java sources or JAR")
elif bindings:
    missing = sorted(required - {p.stem for p in bindings if p.stat().st_size})
    if missing:
        errors.append("Sherpa sources missing: " + ", ".join(missing))
    sources.extend(bindings)
elif require(sherpa):
    if not zipfile.is_zipfile(sherpa):
        errors.append("invalid JAR: " + str(sherpa))
    else:
        with zipfile.ZipFile(sherpa) as z:
            missing = sorted(c for c in required if f"{pkg}/{c}.class" not in z.namelist())
            if missing:
                errors.append("Sherpa classes missing: " + ", ".join(missing))

    jars.append(sherpa)

assets = {}
for name in """
a1_admin.html a1_admin.css a1_admin.js a1_alarms.js a1_music.js a1_xiaozhi.js
dlna-AVTransport.xml dlna-ConnectionManager.xml dlna-RenderingControl.xml
third-party-notices.txt music-catalog.json trust-ca.pem
keywords.txt models/kws/tokens.txt models/kws/encoder.int8.onnx
models/kws/decoder.onnx models/kws/joiner.int8.onnx
wake-wozai48.pcm music-error48.pcm ack48.pcm alarm_dawn.wav alarm_pulse.wav
alarm_birds.wav alarm_glass.wav
""".split():
    p = src / "assets" / name
    if not p.is_file():
        p = private / "assets" / name
    require(p)
    assets[name] = p

libs = {}
for name in ("liba1vad.so", "liba1flac.so", "libfeshim.so", "libonnxruntime.so",
             "libsherpa-onnx-jni.so"):
    entry = "lib/armeabi-v7a/" + name
    p = private / entry
    if require(p):
        with p.open("rb") as f:
            header = f.read(20)
        # ELF32, little endian, ET_DYN, EM_ARM
        if header[:6] != b"\x7fELF\x01\x01" or header[16:20] != b"\x03\x00\x28\x00":
            errors.append(f"expected a 32-bit ARM shared library: {p}")
    libs[entry] = p

if errors:
    raise SystemExit("Offline inputs incomplete. See docs/BUILD.md\n- " + "\n- ".join(errors))
print("Offline input checks passed.", flush=True)
if check:
    raise SystemExit(0)

def run(*cmd):
    subprocess.run([str(v) for v in cmd], check=True)

out = Path("build")
out.mkdir(exist_ok=True)
target = out / "dingdong-a1-unsigned.apk"
with tempfile.TemporaryDirectory(dir=out) as stage:
    work = Path(stage)
    classes, dex, files = (work / name for name in ("classes", "dex", "assets"))
    classes.mkdir()
    dex.mkdir()
    for name, p in assets.items():
        dest = files / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(p, dest)
    run("javac", "-source", "8", "-target", "8", "-proc:none", "-encoding", "UTF-8",
        "-bootclasspath", platform, "-classpath", os.pathsep.join(map(str, jars)),
        "-d", classes, *sources)
    for name in ("MainActivity", "WakeService", "BootReceiver", "CmdReceiver"):
        if not (classes / "com/dingdong/wake" / (name + ".class")).is_file():
            raise SystemExit(f"Missing manifest component: {name}")
    run(bt / "d8", "--lib", platform, "--min-api", "19", "--output", dex,
        *jars, *sorted(classes.rglob("*.class")))
    if sorted(dex.glob("*.dex")) != [dex / "classes.dex"]:
        raise SystemExit("Android 4.4 needs a single classes.dex for this app")
    raw, aligned = work / "raw.apk", work / "aligned.apk"
    run(bt / "aapt", "package", "-M", manifest, "-A", files, "-I", platform, "-F", raw)
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED) as z:
        z.write(dex / "classes.dex", "classes.dex")
        for name, p in libs.items():
            z.write(p, name)
    run(bt / "zipalign", "4", raw, aligned)
    run(bt / "zipalign", "-c", "4", aligned)
    with zipfile.ZipFile(aligned) as z:
        expected = set(libs) | {"assets/" + name for name in assets} | {"classes.dex", "AndroidManifest.xml"}
        if not expected.issubset(z.namelist()) or z.testzip():
            raise SystemExit("APK validation failed")
    aligned.replace(target)
print("Unsigned APK:", target)
PY

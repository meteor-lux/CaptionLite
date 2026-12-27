#!/usr/bin/env python3
"""Download build-time dependencies for CaptionLite.

The files are intentionally not committed to Git:
  - Android 34 platform jar (compile only)
  - R8/D8 (dex compiler)
  - Vosk Android AAR (Java classes + arm64 native lib)
  - JNA Android AAR (Java classes + arm64 native lib)
  - Vosk small Chinese/English/Japanese models (bundled into the APK at build time)
"""
import os
import shutil
import sys
import time
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
os.chdir(ROOT)

UA = {"User-Agent": "CaptionLite-build/0.1"}
PARTS = 8
PARALLEL_THRESHOLD = 8 * 1024 * 1024

PLATFORM_ZIP = "https://dl.google.com/android/repository/platform-34-ext12_r01.zip"
PLATFORM_MEMBER = "android-34-ext12/android.jar"
PLATFORM_JAR_SIZE = 26439984

VOSK_AAR = "https://repo1.maven.org/maven2/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar"
JNA_AAR = "https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar"
R8_JAR = "https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.3.37/r8-8.3.37.jar"
MODEL_CN = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip"
MODEL_EN = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
MODEL_JA = "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip"


def log(msg):
    print(msg, flush=True)


def remote_size(url):
    try:
        req = urllib.request.Request(url, headers={**UA, "Range": "bytes=0-0"})
        with urllib.request.urlopen(req, timeout=60) as r:
            if r.status != 206:
                return None
            cr = r.headers.get("Content-Range", "")
            if "/" not in cr:
                return None
            return int(cr.rsplit("/", 1)[1])
    except Exception:
        return None


def download_single(url, tmp, expected):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=180) as r, open(tmp, "wb") as f:
        total = expected or int(r.headers.get("Content-Length") or 0)
        got = 0
        last = 0
        while True:
            block = r.read(1024 * 1024)
            if not block:
                break
            f.write(block)
            got += len(block)
            if got - last >= 10 * 1024 * 1024:
                last = got
                log(f"    {got / 1048576:.1f} / {total / 1048576:.1f} MiB")


def download_part(url, start, end, dest):
    want = end - start + 1
    if os.path.exists(dest) and os.path.getsize(dest) == want:
        return dest
    err = None
    for attempt in range(5):
        try:
            req = urllib.request.Request(url, headers={**UA, "Range": f"bytes={start}-{end}"})
            with urllib.request.urlopen(req, timeout=180) as r, open(dest, "wb") as f:
                got = 0
                while True:
                    block = r.read(512 * 1024)
                    if not block:
                        break
                    f.write(block)
                    got += len(block)
            if got == want:
                return dest
            err = OSError(f"short read {got}/{want}")
        except Exception as e:  # retry transient network failures
            err = e
        time.sleep(2 + attempt * 2)
    raise OSError(f"chunk download failed: {dest}: {err}")


def download_parallel(url, total, tmp):
    parts_dir = tmp + ".parts"
    os.makedirs(parts_dir, exist_ok=True)
    chunk = (total + PARTS - 1) // PARTS
    jobs = []
    for i in range(PARTS):
        start = i * chunk
        end = min(total - 1, (i + 1) * chunk - 1)
        if start <= end:
            jobs.append((i, start, end, os.path.join(parts_dir, f"{i:02d}")))

    with ThreadPoolExecutor(max_workers=len(jobs)) as ex:
        futures = [ex.submit(download_part, url, s, e, d) for _, s, e, d in jobs]
        files = [f.result() for f in futures]

    with open(tmp, "wb") as out:
        for p in files:
            with open(p, "rb") as src:
                shutil.copyfileobj(src, out, length=1024 * 1024)
    shutil.rmtree(parts_dir, ignore_errors=True)


def fetch(url, dest, expected=None, force=False):
    if not force and os.path.exists(dest):
        size = os.path.getsize(dest)
        if expected is None or size == expected:
            log(f"[ok] {dest} ({size} bytes)")
            return
    os.makedirs(os.path.dirname(dest) or ".", exist_ok=True)
    log(f"[get] {dest}")
    total = remote_size(url) or expected
    tmp = dest + ".download"
    try:
        if total and total >= PARALLEL_THRESHOLD:
            log(f"      parallel download: {total / 1048576:.1f} MiB, {PARTS} parts")
            download_parallel(url, total, tmp)
        else:
            download_single(url, tmp, total)
        size = os.path.getsize(tmp)
        if total and size != total:
            raise OSError(f"size mismatch: got {size}, expected {total}")
        os.replace(tmp, dest)
        log(f"[ok] {dest} ({size} bytes)")
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


def extract_member(archive, member, dest):
    os.makedirs(os.path.dirname(dest) or ".", exist_ok=True)
    with zipfile.ZipFile(archive) as z:
        data = z.read(member)
    with open(dest, "wb") as f:
        f.write(data)
    log(f"[extract] {dest} ({len(data)} bytes)")


def main():
    force = "--force" in sys.argv
    platform_zip = "dl/platform-34.zip"
    fetch(PLATFORM_ZIP, platform_zip, 63559957, force)
    extract_member(platform_zip, PLATFORM_MEMBER, "sdk/android-34-ext12/android.jar")

    fetch(R8_JAR, "dl/r8.jar", 16628796, force)

    vosk_aar = "dl/vosk-android-0.3.47.aar"
    fetch(VOSK_AAR, vosk_aar, 12297565, force)
    extract_member(vosk_aar, "classes.jar", "libs/vosk/classes.jar")
    extract_member(vosk_aar, "jni/arm64-v8a/libvosk.so",
                   "libs/vosk/jni/arm64-v8a/libvosk.so")

    jna_aar = "dl/jna-5.13.0.aar"
    fetch(JNA_AAR, jna_aar, 517278, force)
    extract_member(jna_aar, "classes.jar", "libs/jna/classes.jar")
    extract_member(jna_aar, "jni/arm64-v8a/libjnidispatch.so",
                   "libs/jna/jni/arm64-v8a/libjnidispatch.so")

    fetch(MODEL_CN, "dl/model-cn.zip", 43898754, force)
    fetch(MODEL_EN, "dl/model-en.zip", 41205931, force)
    fetch(MODEL_JA, "dl/model-ja.zip", 49704573, force)

    for p in ["sdk/android-34-ext12/android.jar", "dl/r8.jar",
              "libs/vosk/classes.jar", "libs/vosk/jni/arm64-v8a/libvosk.so",
              "libs/jna/classes.jar", "libs/jna/jni/arm64-v8a/libjnidispatch.so",
              "dl/model-cn.zip", "dl/model-en.zip", "dl/model-ja.zip"]:
        if not os.path.exists(p) or os.path.getsize(p) == 0:
            raise SystemExit(f"missing dependency after fetch: {p}")
    log("\nAll build dependencies are ready. Run ./build.sh")


if __name__ == "__main__":
    main()

"""Builds the F-Droid source that Vector can be installed from, as static files in build/fdroid.

    python fdroid/build.py Vector-2.0.apk

It needs Pillow and qrcode, a JDK (JAVA_HOME), aapt2 and apksigner (ANDROID_HOME), and the source's own signing key:
fdroid-repo.jks, with its password in fdroid.properties. Neither belongs in version control. Whoever loses the key has
to start a new source, which everyone must add again.

The format is that of fdroidserver (index.py), which doesn't run on Windows.
"""
import hashlib, html, json, os, re, shutil, subprocess, sys, time, zipfile
from pathlib import Path

import qrcode

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "build" / "fdroid"
REPO = OUT / "fdroid" / "repo"
ADDRESS = "https://happygamergoose.github.io/Vector/fdroid/repo"
SOURCE = "https://github.com/HappyGamerGoose/Vector"
ID = "com.vector.agent"
EN = "en-US"
SUMMARY = "Does the tasks you type by using your phone, with an AI model you choose"
DESCRIPTION = (
    "You type a task, such as \"Set an alarm for 7:30 tomorrow\". Vector looks at the screen, asks a vision model what to do next, and does it.\n\n"
    "It uses Android's Accessibility service to see and control the screen. During a task, screenshots and the text on screen go to the API "
    "that you connect. Between tasks nothing is read or sent.\n\n"
    "Vector asks you before steps such as sending, paying or deleting, but the model can make mistakes. Stay with the phone when a task "
    "involves money or messages.\n\n"
    "You need your own API for a model that accepts images."
)
SCREENSHOTS = ["task", "step-check", "done", "ask-before-buying", "history"]

EXE = ".exe" if os.name == "nt" else ""
JAVA = Path(os.environ["JAVA_HOME"]) / "bin"
TOOLS = max((Path(os.environ["ANDROID_HOME"]) / "build-tools").iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])
PASSWORD = re.search(r"^storePassword=(.+)$", (ROOT / "fdroid.properties").read_text(), re.M)[1].strip()
KEYSTORE, ALIAS = ROOT / "fdroid-repo.jks", "repo"


def run(*args):
    return subprocess.run([str(a) for a in args], check=True, capture_output=True, env={**os.environ, "PW": PASSWORD}).stdout


def entry(path):
    data = path.read_bytes()
    return {"name": "/" + path.relative_to(REPO).as_posix(), "sha256": hashlib.sha256(data).hexdigest(), "size": len(data)}


def write(name, content):
    path = REPO / name
    path.write_text(json.dumps(content, ensure_ascii=False), encoding="utf-8")
    return path


def signed(name):
    jar = (REPO / name).with_suffix(".jar")
    with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as z:
        z.write(REPO / name, name)
    run(JAVA / f"jarsigner{EXE}", "-keystore", KEYSTORE, "-storepass:env", "PW", "-digestalg", "SHA-256", "-sigalg", "SHA256withRSA", jar, ALIAS)


def main(apk):
    shutil.rmtree(OUT, ignore_errors=True)
    REPO.mkdir(parents=True)
    now = int(time.time() * 1000)
    file = shutil.copy(apk, REPO / apk.name)

    badging = run(TOOLS / f"aapt2{EXE}", "dump", "badging", apk).decode("utf-8")
    package, code, version = re.search(r"package: name='(.+?)' versionCode='(\d+)' versionName='(.+?)'", badging).groups()
    assert package == ID, package
    minimum = int(re.search(r"(?:minSdkVersion|sdkVersion):'(\d+)'", badging)[1])
    target = int(re.search(r"targetSdkVersion:'(\d+)'", badging)[1])
    permissions = re.findall(r"uses-permission: name='(.+?)'", badging)
    certificates = run(JAVA / f"java{EXE}", "-jar", TOOLS / "lib" / "apksigner.jar", "verify", "--print-certs", apk).decode()
    signer = re.search(r"certificate SHA-256 digest: ([0-9a-f]{64})", certificates)[1]
    fingerprint = hashlib.sha256(run(JAVA / f"keytool{EXE}", "-exportcert", "-keystore", KEYSTORE, "-storepass:env", "PW", "-alias", ALIAS)).hexdigest().upper()

    (REPO / "icons").mkdir()
    icon = Path(shutil.copy(ROOT / "docs" / "icon.png", REPO / "icons" / "icon.png"))
    (REPO / ID / EN / "phoneScreenshots").mkdir(parents=True)
    app_icon = Path(shutil.copy(icon, REPO / ID / EN / "icon.png"))
    pictures = [Path(shutil.copy(ROOT / "docs" / "screenshots" / f"{n}.png", REPO / ID / EN / "phoneScreenshots" / f"{i}_{n}.png")) for i, n in enumerate(SCREENSHOTS, 1)]

    about = "Vector, straight from its developer."
    apk_entry = entry(Path(file))
    v2 = {
        "repo": {
            "name": {EN: "Vector"}, "description": {EN: about}, "icon": {EN: entry(icon)}, "address": ADDRESS, "timestamp": now,
            "categories": {"System": {"name": {EN: "System"}}},
        },
        "packages": {ID: {
            "metadata": {
                "added": now, "lastUpdated": now, "categories": ["System"], "license": "MIT", "sourceCode": SOURCE, "issueTracker": SOURCE + "/issues",
                "changelog": SOURCE + "/releases", "authorName": "HappyGamerGoose", "name": {EN: "Vector"}, "summary": {EN: SUMMARY},
                "description": {EN: DESCRIPTION}, "icon": {EN: entry(app_icon)}, "screenshots": {"phone": {EN: [entry(p) for p in pictures]}},
                "preferredSigner": signer,
            },
            "versions": {apk_entry["sha256"]: {
                "added": now, "file": apk_entry,
                "manifest": {
                    "versionName": version, "versionCode": int(code), "usesSdk": {"minSdkVersion": minimum, "targetSdkVersion": target},
                    "signer": {"sha256": [signer]}, "usesPermission": [{"name": p} for p in permissions],
                },
            }},
        }},
    }
    index = entry(write("index-v2.json", v2))
    write("entry.json", {"timestamp": now, "version": 20002, "index": {**index, "numPackages": 1}, "diffs": {}})
    signed("entry.json")

    # For older apps than F-Droid 1.16.
    write("index-v1.json", {
        "repo": {"timestamp": now, "version": 20002, "name": "Vector", "icon": "icon.png", "address": ADDRESS, "description": about},
        "requests": {"install": [], "uninstall": []},
        "apps": [{
            "packageName": ID, "name": "Vector", "summary": SUMMARY, "description": DESCRIPTION, "categories": ["System"], "license": "MIT",
            "sourceCode": SOURCE, "issueTracker": SOURCE + "/issues", "changelog": SOURCE + "/releases", "authorName": "HappyGamerGoose", "icon": "icon.png",
            "suggestedVersionCode": code, "suggestedVersionName": version, "added": now, "lastUpdated": now,
            "localized": {EN: {"icon": "icon.png", "phoneScreenshots": [p.name for p in pictures]}},
        }],
        "packages": {ID: [{
            "packageName": ID, "versionName": version, "versionCode": int(code), "apkName": apk.name, "hash": apk_entry["sha256"], "hashType": "sha256",
            "size": apk_entry["size"], "minSdkVersion": minimum, "targetSdkVersion": target, "signer": signer, "added": now,
            "uses-permission": [[p, None] for p in permissions],
        }]},
    })
    signed("index-v1.json")

    link = f"{ADDRESS}?fingerprint={fingerprint}"
    qrcode.make(link, border=3, box_size=8).save(OUT / "qr.png")
    shutil.copy(icon, OUT / "icon.png")
    page = (ROOT / "fdroid" / "page.html").read_text(encoding="utf-8")
    for name, value in {"LINK": link, "APP_LINK": link.replace("https://", "fdroidrepos://"), "FINGERPRINT": fingerprint, "VERSION": version}.items():
        page = page.replace("{{" + name + "}}", html.escape(value))
    (OUT / "index.html").write_text(page, encoding="utf-8")
    (REPO / "index.html").write_text('<!doctype html><meta http-equiv="refresh" content="0; url=../../"><a href="../../">Vector for F-Droid</a>', encoding="utf-8")
    (OUT / ".nojekyll").touch()
    print(f"Vector {version} ({code})\n{link}")


if __name__ == "__main__":
    main(Path(sys.argv[1]))

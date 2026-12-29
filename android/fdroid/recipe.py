#!/usr/bin/env python3
"""F-Droid's recipe for an app, for its last version for everybody (README, "F-Droid"):

    fdroid/recipe.py birthday > ~/fdroiddata/metadata/com.cocoparrot.birthday.yml
    fdroid rewritemeta com.cocoparrot.birthday && fdroid lint com.cocoparrot.birthday   # in ~/fdroiddata

Only for the first one sent to F-Droid: after that it finds the tags and adds the versions by itself.
"""
import re
import subprocess
import sys
from pathlib import Path

ANDROID = Path(__file__).parent.parent
REPO = "https://github.com/oxcl/cocoparrot"
KEY = re.search(r"^KEY=(\w+)", (ANDROID / "release.sh").read_text(), re.M)[1]
CATEGORIES = {
    "assistant": ["AI Chat"],
    "birthday": ["Calendar & Agenda", "Contact"],
    "calendar": ["Calendar & Agenda"],
    "cloud": ["Notification", "Push"],
    "dialer": ["Contact", "Phone & SMS"],
    "dictation": ["Speech Recognizer"],
    "jobs": ["Task"],
    "mail": ["Email"],
    "messenger": ["Messaging", "Phone & SMS"],
    "pills": ["Medication"],
}
# The 22 that CI builds with (.github/actions/npm-setup): it packs the servers in the APK.
NODE, NODE_SHA256 = "22.24.0", "041b90ba23e6cdf953295aa9eb437e4eba1e161eb492d52b63c1860ae428a463"


def main(app):
    folder = ANDROID / "apps" / app
    gradle = (folder / "build.gradle.kts").read_text()
    cloud = app == "cloud"
    version = (folder / "VERSION").read_text().strip()
    code = version.rsplit(".", 1)[1]
    commit = subprocess.run(["git", "rev-parse", f"{app}-v{code}^{{commit}}"], cwd=ANDROID, capture_output=True, text=True, check=True).stdout.strip()
    build = {
        "versionName": version,
        "versionCode": code,
        "commit": commit,
        "subdir": f"android/apps/{app}",
        "sudo": [],
        "gradle": ["foss" if cloud else "yes"],
        # Google's push, which only Coco Cloud's other build has.
        "rm": ["android/central-mirror.init.gradle.kts", "android/core/push-fcm"] + ([] if cloud else ["android/apps/cloud"]),
        "prebuild": ["sed -i -e '/push-fcm/d' build.gradle.kts"] if cloud else [],
        "build": [],
    }
    if "plugins.coco.server" in gradle:
        build["sudo"] += [
            f"curl -Lo node.tar.gz https://nodejs.org/dist/v{NODE}/node-v{NODE}-linux-x64.tar.gz",
            f'echo "{NODE_SHA256} node.tar.gz" | sha256sum -c -',
            "tar xzf node.tar.gz --strip-components=1 -C /usr/local/",
        ]
        build["build"] += ["npm --prefix ../../.. ci --no-audit --no-fund"]
    if "plugins.coco.rust" in gradle:
        rust = re.search(r"rustup toolchain install (\S+)", (ANDROID / "../.github/actions/android-setup/action.yml").read_text())[1]
        plugin = (ANDROID / "build-logic/convention/src/main/kotlin/CocoRustPlugin.kt").read_text()
        build["sudo"] += ["apt-get update", "apt-get install -y rustup"]
        build["build"] += [f"rustup toolchain install {rust} --profile minimal --target aarch64-linux-android,x86_64-linux-android", f"rustup default {rust}"]
        build["ndk"] = re.search(r'NDK = "([\d.]+)"', plugin)[1]

    lines = ["Categories:"] + [f"  - {c}" for c in CATEGORIES[app]]
    lines += ["License: GPL-3.0-only", f"SourceCode: {REPO}", f"IssueTracker: {REPO}/issues", ""]
    lines += [f"AutoName: Coco {app.capitalize()}", ""]
    lines += ["RepoType: git", f"Repo: {REPO}.git", f"Binaries: {REPO}/releases/download/{app}-v%c/coco-{app}{'-foss' if cloud else ''}.apk", "", "Builds:"]
    mark = "  - "
    for key, value in build.items():
        if isinstance(value, list):
            if value:
                lines += [f"{mark}{key}:"] + [f"      - {v}" for v in value]
        else:
            lines.append(f"{mark}{key}: {value}")
        mark = "    "
    lines += ["", f"AllowedAPKSigningKeys: {KEY}", "", "AutoUpdateMode: Version", f"UpdateCheckMode: Tags ^{app}-v\\d+$"]
    lines += [f"UpdateCheckData: android/apps/{app}/VERSION|0\\.1\\.(\\d+)|.|(0\\.1\\.\\d+)", f"CurrentVersion: {version}", f"CurrentVersionCode: {code}"]
    print("\n".join(lines))


main(sys.argv[1])

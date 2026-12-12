#!/usr/bin/env python3
"""Inject RnnDrive's Kotlin native layer into the generated Android project.

Run from the repo root AFTER `tauri android init` (CI does this). Copies
scripts/android-native/*.kt into the generated project (overwriting the
template MainActivity.kt) and patches AndroidManifest.xml with the
foreground-service entry and permissions. Idempotent; fails loudly if the
generated project is missing.

The Kotlin sources live under scripts/ (not in gen/android) so the
generated Android project itself is never committed.
"""
import pathlib
import re
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "scripts" / "android-native"
GEN_DIR = ROOT / "app" / "src-tauri" / "gen" / "android"
JAVA_DIR = GEN_DIR / "app" / "src" / "main" / "java" / "com" / "rnnclip" / "rnndrive"
MANIFEST = GEN_DIR / "app" / "src" / "main" / "AndroidManifest.xml"

PERMISSIONS = [
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.WAKE_LOCK",
]

SERVICE_ENTRY = """        <service
            android:name=".UploadForegroundService"
            android:exported="false"
            android:foregroundServiceType="dataSync" />
"""


def main() -> int:
    if not GEN_DIR.is_dir():
        print(f"ERROR: generated Android project not found at {GEN_DIR}", file=sys.stderr)
        print("Run `tauri android init` first.", file=sys.stderr)
        return 1
    if not MANIFEST.is_file():
        print(f"ERROR: AndroidManifest.xml not found at {MANIFEST}", file=sys.stderr)
        return 1

    JAVA_DIR.mkdir(parents=True, exist_ok=True)
    for name in ("MainActivity.kt", "UploadForegroundService.kt"):
        src = SRC_DIR / name
        if not src.is_file():
            print(f"ERROR: missing Kotlin source {src}", file=sys.stderr)
            return 1
        shutil.copyfile(src, JAVA_DIR / name)
        print(f"injected {name} -> {JAVA_DIR / name}")

    manifest = MANIFEST.read_text()
    changed = False

    for permission in PERMISSIONS:
        if permission not in manifest:
            entry = f'    <uses-permission android:name="{permission}" />\n'
            if "<application" not in manifest:
                print("ERROR: no <application> tag in manifest", file=sys.stderr)
                return 1
            manifest = manifest.replace("<application", entry + "    <application", 1)
            changed = True
            print(f"manifest: added permission {permission}")

    if "UploadForegroundService" not in manifest:
        if "</application>" not in manifest:
            print("ERROR: no </application> tag in manifest", file=sys.stderr)
            return 1
        manifest = manifest.replace(
            "</application>", SERVICE_ENTRY + "    </application>", 1
        )
        changed = True
        print("manifest: added UploadForegroundService entry")

    if changed:
        MANIFEST.write_text(manifest)
    else:
        print("manifest: already patched, nothing to do")

    # R8 minification renames/strips the @JvmStatic methods Rust calls via
    # JNI reflection unless kept. @Keep annotations cover it, and these
    # explicit rules are belt-and-braces.
    proguard = GEN_DIR / "app" / "proguard-rules.pro"
    rules = (
        "\n# RnnDrive JNI entry points (called from Rust by name)\n"
        "-keep class com.rnnclip.rnndrive.MainActivity { *; }\n"
        "-keep class com.rnnclip.rnndrive.UploadForegroundService { *; }\n"
    )
    existing = proguard.read_text() if proguard.exists() else ""
    if "com.rnnclip.rnndrive.MainActivity" not in existing:
        proguard.write_text(existing + rules)
        print("proguard-rules.pro: added RnnDrive JNI keep rules")
    else:
        print("proguard-rules.pro: keep rules already present")

    # Sanity: the injected MainActivity must be the one Rust looks up.
    main_activity = (JAVA_DIR / "MainActivity.kt").read_text()
    for needle in ("package com.rnnclip.rnndrive", "class MainActivity : TauriActivity()"):
        if needle not in main_activity:
            print(f"ERROR: injected MainActivity.kt missing {needle!r}", file=sys.stderr)
            return 1
    print("android native layer injected OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

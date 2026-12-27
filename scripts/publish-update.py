#!/usr/bin/env python3
"""Generate the in-app update manifest for a built APK (v2.6.5).

Usage:
  python3 scripts/publish-update.py \
      --apk build/outputs/phone-server-debug.apk \
      --apk-url https://<temporary-storage>/phone-server-debug.apk \
      --notes "这次改了什么" \
      [--version-code 41 --version-name 2.6.6] \
      [--min-version-code 39] \
      [--out build/outputs/manifest.json]

versionCode/versionName default to the values in
app/src/main/AndroidManifest.xml (the version just built).
The script computes sha256 + size from the APK file, writes
manifest.json, and prints:
  1. the manifest URL placeholder to fill after uploading
     manifest.json next to the APK, and
  2. the deep link to send the user in chat:
     phoneserver://update?manifest=<url-encoded manifest url>
     (pass --manifest-url once the manifest is uploaded to get
     the ready-to-send link), plus the https fallback form.

Release flow each time:
  1. build the APK (scripts/build-apk.sh), bump version first
  2. upload the APK to temporary https storage -> direct link
  3. run this script with --apk-url <that link>
  4. upload manifest.json -> direct https link
  5. re-run with --manifest-url <manifest link> (or encode it
     yourself) and send the deep link in chat; the user taps it,
     the app saves the address, checks, downloads in the
     background, verifies SHA-256/package/signature, backs up
     the site, then opens the system installer (user taps 安装).
  6. If the chat client will not make phoneserver:// tappable,
     send the manifest URL itself: the user copies it into
     软件更新 -> 更新设置 -> 粘贴 -> 保存并检查 (once; after
     that the app checks daily by itself).
"""
import argparse
import hashlib
import json
import pathlib
import re
import sys
import urllib.parse

ROOT = pathlib.Path(__file__).resolve().parent.parent


def manifest_defaults():
    text = (ROOT / "app/src/main/AndroidManifest.xml").read_text(
        encoding="utf-8")
    code = re.search(r'android:versionCode="(\d+)"', text)
    name = re.search(r'android:versionName="([^"]+)"', text)
    return (int(code.group(1)) if code else 0,
            name.group(1) if name else "")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--apk", required=True, help="path to built APK")
    ap.add_argument("--apk-url", required=True,
                    help="https direct-download URL of the uploaded APK")
    ap.add_argument("--notes", default="",
                    help="update notes shown in the app (plain words)")
    ap.add_argument("--version-code", type=int, default=0)
    ap.add_argument("--version-name", default="")
    ap.add_argument("--min-version-code", type=int, default=0,
                    help="oldest installed versionCode that may "
                         "update directly (0 = no floor)")
    ap.add_argument("--manifest-url", default="",
                    help="https URL where manifest.json will live; "
                         "used to print the ready deep link")
    ap.add_argument("--out", default=str(
        ROOT / "build/outputs/manifest.json"))
    args = ap.parse_args()

    apk = pathlib.Path(args.apk)
    if not apk.is_file():
        sys.exit(f"APK not found: {apk}")
    if not args.apk_url.startswith("https://"):
        sys.exit("--apk-url must be https (the app refuses http)")

    def_code, def_name = manifest_defaults()
    version_code = args.version_code or def_code
    version_name = args.version_name or def_name
    if version_code <= 0 or not version_name:
        sys.exit("could not determine version; pass --version-code "
                 "and --version-name")

    digest = hashlib.sha256()
    with apk.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)

    # v2.10.5: backup download routes for mainland connections
    # without a VPN. Keep in sync with UpdateCore.MIRROR_PREFIXES.
    # Older apps ignore the field; the app verifies SHA-256 +
    # signing certificate whichever route delivered the file.
    mirror_prefixes = [
        "https://gh.monlor.com/",
        "https://gh.dpik.top/",
        "https://gh-proxy.org/",
        "https://gh.sixyin.com/",
        "https://ghproxy.vip/",
        "https://ghproxy.net/",
    ]
    mirrors = [p + args.apk_url for p in mirror_prefixes] \
        if args.apk_url.startswith("https://github.com/") else []
    manifest = {
        "versionCode": version_code,
        "versionName": version_name,
        "apkUrl": args.apk_url,
        "mirrors": mirrors,
        "sha256": digest.hexdigest(),
        "size": apk.stat().st_size,
        "notes": args.notes,
        "minVersionCode": args.min_version_code,
    }
    out = pathlib.Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2)
                   + "\n", encoding="utf-8")

    print(f"manifest written: {out}")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))
    manifest_url = args.manifest_url or \
        "https://<upload-manifest.json-then-fill-this>/manifest.json"
    encoded = urllib.parse.quote(manifest_url, safe="")
    print("\nSend the user ONE of these in chat:")
    print(f"  deep link : phoneserver://update?manifest={encoded}")
    print(f"  https form: https://phoneserver.app/update"
          f"?manifest={encoded}")
    print(f"  or just the manifest URL to paste in 更新设置: "
          f"{manifest_url}")
    if not args.manifest_url:
        print("\nUpload manifest.json, then re-run with "
              "--manifest-url <its https link> for the final link.")


if __name__ == "__main__":
    main()

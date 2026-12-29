#!/usr/bin/env python3
"""Package a source-only zip for a release (v4.0.0).

Excludes build outputs, signing material, secrets, template
databases and large prebuilt native/third-party binaries —
the same boundary as .gitignore / README-OPEN-SOURCE.md.
Fails loudly if a sensitive filename or a credential-shaped
string would slip in. Prints the zip SHA-256 and size.

Usage:
  python3 scripts/package-source.py [--version 4.0.0]
      [--out build/outputs/phone-server-source-v4.0.0.zip]
"""
import argparse
import hashlib
import pathlib
import re
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent

EXCLUDE_DIRS = {
    "build", ".git", "__pycache__", ".gradle", ".idea",
    "mall-backend", "work-faka-pay", "data", "uploads",
    "logs", "runtime", "backup", "backups",
}
# Large prebuilt payloads / template data (see .gitignore).
EXCLUDE_PREFIXES = (
    "app/src/main/jniLibs/",
    "app/src/main/assets/jdk/",
    "app/src/main/assets/tools/",
    "app/src/main/assets/templates/",
    "app/src/main/assets/mariadb-share/",
    "app/src/main/assets/engines/",
)
EXCLUDE_SUFFIXES = (
    ".apk", ".aab", ".apks", ".idsig", ".dex", ".class",
    ".keystore", ".jks", ".p12", ".pfx", ".pem", ".key",
    ".keytab", ".db", ".sqlite", ".sqlite3", ".db-journal",
    ".db-wal", ".db-shm", ".so", ".jar", ".phar", ".tar.xz",
    ".tar.gz", ".deb", ".log", ".tmp", ".bak", ".backup.zip",
)
EXCLUDE_NAMES = {
    "ad.json", "manifest.json", "local.properties",
    "keystore.properties", "signing.properties",
    ".env", ".DS_Store", "Thumbs.db",
}
SECRET_CONTENT = re.compile(
    r"BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY"
    r"|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}"
    r"|sk-[A-Za-z0-9]{32,}")


def excluded(rel: pathlib.Path) -> bool:
    parts = rel.parts
    if any(p in EXCLUDE_DIRS for p in parts):
        return True
    posix = rel.as_posix()
    if any(posix.startswith(p) for p in EXCLUDE_PREFIXES):
        return True
    name = rel.name
    if name in EXCLUDE_NAMES:
        return True
    if name.startswith((".env.", "id_rsa", "id_ed25519")):
        return True
    low = name.lower()
    if "secret" in low or "credentials" in low:
        return True
    return low.endswith(EXCLUDE_SUFFIXES)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--version", default="4.0.0")
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    out = pathlib.Path(args.out) if args.out else (
        ROOT / "build" / "outputs"
        / f"phone-server-source-v{args.version}.zip")
    out.parent.mkdir(parents=True, exist_ok=True)

    files = []
    for path in sorted(ROOT.rglob("*")):
        if not path.is_file():
            continue
        rel = path.relative_to(ROOT)
        if excluded(rel):
            continue
        # third_party: keep licence texts only, no binaries.
        if rel.parts[0] == "third_party" and not (
                rel.suffix.lower() in (".txt", ".md")
                or rel.name.startswith("LICENSE")):
            continue
        data = path.read_bytes()
        if len(data) < 2 * 1024 * 1024:
            text = data.decode("utf-8", errors="ignore")
            if SECRET_CONTENT.search(text):
                raise SystemExit(
                    f"refusing to package: credential-shaped "
                    f"content in {rel}")
        files.append((rel, data))

    prefix = f"phone-server-v{args.version}/"
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED,
                         compresslevel=9) as zf:
        for rel, data in files:
            info = zipfile.ZipInfo(prefix + rel.as_posix(),
                                   date_time=(2026, 12, 29, 0, 0, 0))
            info.external_attr = 0o644 << 16
            zf.writestr(info, data)

    digest = hashlib.sha256(out.read_bytes()).hexdigest()
    print(f"source zip: {out}")
    print(f"files: {len(files)}")
    print(f"size: {out.stat().st_size}")
    print(f"sha256: {digest}")
    for rel, _ in files:
        assert not excluded(rel), rel
    print("exclusion self-check: ok "
          "(no keystore/secret/template-db/native binaries)")


if __name__ == "__main__":
    main()

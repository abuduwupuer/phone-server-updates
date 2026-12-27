#!/usr/bin/env bash
# Fetch Android arm64 OpenJDK 17 (Termux official repo) and build the trimmed
# runtime image in third_party/openjdk-android/. See docs/JAVA-RUNTIME-RESEARCH.md.
# Requires: curl, ar, tar+xz, python3, readelf, and a host JDK 17 (for jlink;
# same major version as the target). Host JDK is only a build tool.
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$PROJECT_DIR/third_party/openjdk-android"
DEBS="$OUT/debs"
mkdir -p "$DEBS"
WORK="$(mktemp -d "$OUT/.work.XXXXXX")"  # not /tmp: extraction needs ~400MB
trap 'rm -rf "$WORK"' EXIT
BASE="https://packages.termux.dev/apt/termux-main"
HOST_JDK="${HOST_JDK:-$HOME/workspace/toolchains/jdk}"
[ -x "$HOST_JDK/bin/jlink" ] || { echo "host JDK17 not found at $HOST_JDK (set HOST_JDK)"; exit 1; }
"$HOST_JDK/bin/java" -version 2>&1 | grep -q 'version "17' || { echo "host JDK must be 17.x"; exit 1; }
mkdir -p "$DEBS"

# path-in-repo  sha256  (hashes from the repo Packages index, verified 2026-12-25)
fetch() {
  local rel="$1" sha="$2" file
  file="$(basename "$rel")"
  if [ ! -f "$DEBS/$file" ]; then curl -fSL --retry 3 -o "$DEBS/$file" "$BASE/$rel"; fi
  echo "$sha  $DEBS/$file" | sha256sum -c -
}
fetch pool/main/o/openjdk-17/openjdk-17_17.0.21.1_aarch64.deb        2a5d2dd9da2bca153877b664a100495262562c4a7bb6c850b00c1d6412b4c6b8
fetch pool/main/o/openjdk-17-x/openjdk-17-x_17.0.21.1_aarch64.deb    9a2951258d0fe95c0f2fc5f9830f93932248f4206d0b2c90f362eaf3fb30152d
fetch pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb    0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
fetch pool/main/liba/libandroid-spawn/libandroid-spawn_0.3_aarch64.deb    7988fa788ef48ab5da9660443905a2e4099ac36221739d72f5c39acc644b4d1c
fetch pool/main/libi/libiconv/libiconv_1.19.1_aarch64.deb                 a1c6323eff4f660e16ae6f5832356444b3269c19a4f61146355a49e7c4be5ed1
fetch pool/main/libj/libjpeg-turbo/libjpeg-turbo_3.2.2_aarch64.deb        a158c91d6dfc13d12a4168bf7bec95e57498ed39d74bbce2f94a207005d9ee41
fetch pool/main/z/zlib/zlib_1.4_aarch64.deb                               e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e
fetch pool/main/l/littlecms/littlecms_2.20_aarch64.deb                    20be10d39b67e50366e172d11e7f3895fa2a71b5a86139713a101fa1d3b8d015
fetch "pool/main/libc/libc++/libc++_30_aarch64.deb"                      53d0b84a7ba7459024257cb94d5b136fe13ef858567f65a8064b35950799f2ca

extract() { # deb destdir
  mkdir -p "$2/.x" && (cd "$2/.x" && ar x "$1" && tar -xf data.tar.* -C "$2") && rm -rf "$2/.x"
}
extract "$DEBS/openjdk-17_17.0.21.1_aarch64.deb"   "$WORK/main"
extract "$DEBS/openjdk-17-x_17.0.21.1_aarch64.deb" "$WORK/x"
for d in libandroid-shmem_0.7 libandroid-spawn_0.3 libiconv_1.19.1 libjpeg-turbo_3.2.2 zlib_1.4 littlecms_2.20 "libc++_30"; do
  extract "$DEBS/${d}_aarch64.deb" "$WORK/deps"
done
USR=usr/lib/jvm/java-17-openjdk
MAIN="$WORK/main/data/data/com.termux/files/$USR"
XDIR="$WORK/x/data/data/com.termux/files/$USR"
DEPLIB="$WORK/deps/data/data/com.termux/files/usr/lib"

IMG="$OUT/jdk-17.0.21.1-arm64"
rm -rf "$IMG"
# compress=0 on purpose: uncompressed modules xz-pack far smaller
# (16MB vs 37MB) and mmap directly at runtime; disk cost is ~116MB extracted.
# java.desktop.jmod lives in the -x package; everything else in the main one.
"$HOST_JDK/bin/jlink" \
  --module-path "$MAIN/jmods:$XDIR/jmods" \
  --add-modules java.se,jdk.compiler,jdk.jartool,jdk.zipfs,jdk.crypto.ec,jdk.crypto.cryptoki,jdk.localedata,jdk.charsets,jdk.net,jdk.httpserver,jdk.management,jdk.management.agent,jdk.unsupported,jdk.unsupported.desktop,jdk.naming.dns,jdk.naming.rmi,jdk.security.auth,jdk.security.jgss,jdk.xml.dom,jdk.dynalink,jdk.random,jdk.attach,jdk.jfr,jdk.jcmd,jdk.jdwp.agent,jdk.internal.jvmstat,jdk.sctp,jdk.nio.mapmode,java.smartcardio \
  --compress=0 --no-header-files --no-man-pages --strip-java-debug-attributes \
  --output "$IMG"

IMG="$IMG" MAIN="$MAIN" DEPLIB="$DEPLIB" python3 - <<'PY'
import os, shutil, subprocess
IMG, DEB, DEPS = os.environ['IMG'], os.environ['MAIN'], os.environ['DEPLIB']
def is_elf(p):
    try: return open(p,'rb').read(4) == b'\x7fELF'
    except Exception: return False
# jlink copies unstripped ELF from jmods; swap in the stripped ones from the .deb.
for sub in ('bin','lib','lib/server'):
    for name in os.listdir(f'{IMG}/{sub}'):
        src, dst = f'{DEB}/{sub}/{name}', f'{IMG}/{sub}/{name}'
        if os.path.isfile(src) and os.path.isfile(dst) and not os.path.islink(src) and is_elf(src) and is_elf(dst):
            shutil.copyfile(src, dst)
# X11 / ALSA chains are not bundled: headless AWT only, no sound.
for name in ('libawt_xawt.so','libjawt.so','libsplashscreen.so','libfontmanager.so','libjsound.so'):
    p = f'{IMG}/lib/{name}'
    if os.path.exists(p): os.remove(p)
for name, src in {'libandroid-shmem.so':'libandroid-shmem.so','libandroid-spawn.so':'libandroid-spawn.so',
                  'libiconv.so':'libiconv.so','libjpeg.so.8':'libjpeg.so.8.3.2','liblcms2.so':'liblcms2.so',
                  'libz.so.1':'libz.so.1.4','libc++_shared.so':'libc++_shared.so'}.items():
    shutil.copyfile(f'{DEPS}/{src}', f'{IMG}/lib/{name}')
# RUNPATH in the .deb points at the Termux prefix; rewrite in place to
# $ORIGIN-relative (shorter, so a plain string patch is safe) so the tree
# works extracted anywhere and flat inside nativeLibraryDir.
def patch(path, new):
    out = subprocess.run(['readelf','-d',path], capture_output=True, text=True).stdout
    old = next((l.split('[',1)[1].rstrip(']') for l in out.splitlines() if 'RUNPATH' in l or 'RPATH' in l), None)
    if not old: return
    data, ob, nb = open(path,'rb').read(), old.encode(), new.encode()
    assert len(nb) <= len(ob) and ob in data, path
    open(path,'wb').write(data.replace(ob, nb + b'\x00'*(len(ob)-len(nb))))
for name in os.listdir(f'{IMG}/bin'): patch(f'{IMG}/bin/{name}', '$ORIGIN:$ORIGIN/../lib')
for name in os.listdir(f'{IMG}/lib'):
    p = f'{IMG}/lib/{name}'
    if os.path.isfile(p) and is_elf(p): patch(p, '$ORIGIN:$ORIGIN/server')
for name in os.listdir(f'{IMG}/lib/server'): patch(f'{IMG}/lib/server/{name}', '$ORIGIN:$ORIGIN/..')
PY
chmod -R u+rwX,go+rX "$IMG"
tar -C "$OUT" -cf - jdk-17.0.21.1-arm64 | xz -9e > "$OUT/openjdk17-android-arm64.tar.xz"
sha256sum "$OUT/openjdk17-android-arm64.tar.xz"
du -sh "$IMG"

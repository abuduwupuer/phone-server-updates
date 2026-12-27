#!/usr/bin/env bash
# Cross-compile PHP 8.3.38 (official php.net tarball) + dependencies from
# official sources for Android arm64 (API 26) with the official Android NDK.
# Output: $PHP_BUILD/prefix-arm64/bin/php-cgi  (static deps, PIE executable)
# The APK bundles it as lib/arm64-v8a/libphp.so and executes it from
# nativeLibraryDir (same W^X-safe trick as libcloudflared.so).
set -euo pipefail

PHP_BUILD="${PHP_BUILD:-$HOME/workspace/toolchains/php-build}"
SRC="$PHP_BUILD/src"
PREFIX="$PHP_BUILD/prefix-arm64"
NDK="${ANDROID_NDK:-$HOME/workspace/toolchains/android-ndk-r27c}"
API=26
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
export PATH="$TOOLCHAIN/bin:$HOME/workspace/toolchains/autotools/bin:$PATH"
export ANDROID_NDK_ROOT="$NDK"
export CC="aarch64-linux-android${API}-clang"
export CXX="aarch64-linux-android${API}-clang++"
export AR="llvm-ar" RANLIB="llvm-ranlib" STRIP="llvm-strip"
export CFLAGS="-O2 -fPIC -DANDROID -D__ANDROID_API__=$API"
export CXXFLAGS="$CFLAGS"
export LDFLAGS="-L$PREFIX/lib -Wl,-rpath,/system/lib64"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
JOBS="${JOBS:-3}"
mkdir -p "$PREFIX" "$PHP_BUILD/work"
cd "$PHP_BUILD/work"

extract() { # tarball dir
  if [ ! -d "$2" ]; then echo "==> extract $1"; tar xf "$SRC/$1"; fi
}
cmake_build() { # dir extra-args...
  local dir="$1"; shift
  cmake -S "$dir" -B "$dir/build-android" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM="android-$API" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
    -DCMAKE_PREFIX_PATH="$PREFIX" -DCMAKE_FIND_ROOT_PATH="$PREFIX" \
    -DOPENSSL_ROOT_DIR="$PREFIX" -DBUILD_SHARED_LIBS=OFF "$@"
  cmake --build "$dir/build-android" -j"$JOBS"
  cmake --install "$dir/build-android"
}

# ---- zlib ----
extract zlib-1.3.1.tar.gz zlib-1.3.1
if [ ! -f "$PREFIX/lib/libz.a" ]; then
  (cd zlib-1.3.1 && CHOST=aarch64-linux-android ./configure --prefix="$PREFIX" --static && make -j"$JOBS" && make install)
fi

# ---- OpenSSL ----
extract openssl-3.3.2.tar.gz openssl-3.3.2
if [ ! -f "$PREFIX/lib/libssl.a" ]; then
  (cd openssl-3.3.2 && ./Configure android-arm64 -D__ANDROID_API__=$API \
     --prefix="$PREFIX" --openssldir="$PREFIX/ssl" no-shared no-tests no-docs \
     && make -j"$JOBS" && make install_sw)
fi

# ---- SQLite amalgamation ----
if [ ! -f "$PREFIX/lib/libsqlite3.a" ]; then
  rm -rf sqlite-amalgamation-3470200 && unzip -q "$SRC/sqlite-amalgamation-3470200.zip"
  $CC $CFLAGS -DSQLITE_THREADSAFE=1 -DSQLITE_ENABLE_FTS5 -DSQLITE_ENABLE_RTREE \
    -DSQLITE_ENABLE_COLUMN_METADATA -DSQLITE_SECURE_DELETE \
    -c sqlite-amalgamation-3470200/sqlite3.c -o sqlite3.o
  $AR rcs "$PREFIX/lib/libsqlite3.a" sqlite3.o
  mkdir -p "$PREFIX/include" "$PREFIX/lib/pkgconfig"
  cp sqlite-amalgamation-3470200/sqlite3.h sqlite-amalgamation-3470200/sqlite3ext.h "$PREFIX/include/"
  cat > "$PREFIX/lib/pkgconfig/sqlite3.pc" <<EOF
prefix=$PREFIX
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include
Name: SQLite
Description: SQL database engine
Version: 3.47.2
Libs: -L\${libdir} -lsqlite3 -lm -ldl
Cflags: -I\${includedir}
EOF
fi

# ---- Oniguruma (mbstring) ----
extract onig-6.9.9.tar.gz onig-6.9.9
[ -f "$PREFIX/lib/libonig.a" ] || cmake_build onig-6.9.9 -DBUILD_TEST=OFF

# ---- libiconv ----
extract libiconv-1.17.tar.gz libiconv-1.17
if [ ! -f "$PREFIX/lib/libiconv.a" ]; then
  (cd libiconv-1.17 && ./configure --host=aarch64-linux-android --prefix="$PREFIX" \
     --enable-static --disable-shared --disable-nls && make -j"$JOBS" && make install)
fi

# ---- libxml2 ----
extract libxml2-2.13.5.tar.xz libxml2-2.13.5
[ -f "$PREFIX/lib/libxml2.a" ] || cmake_build libxml2-2.13.5 \
  -DLIBXML2_WITH_PYTHON=OFF -DLIBXML2_WITH_LZMA=OFF -DLIBXML2_WITH_ZLIB=ON \
  -DLIBXML2_WITH_ICONV=ON -DLIBXML2_WITH_ICU=OFF -DLIBXML2_WITH_TESTS=OFF \
  -DLIBXML2_WITH_PROGRAMS=OFF -DLIBXML2_WITH_HTTP=OFF -DLIBXML2_WITH_FTP=OFF \
  -DIconv_LIBRARY="$PREFIX/lib/libiconv.a;$PREFIX/lib/libcharset.a" \
  -DIconv_INCLUDE_DIR="$PREFIX/include"

# ---- curl ----
extract curl-8.11.1.tar.xz curl-8.11.1
[ -f "$PREFIX/lib/libcurl.a" ] || cmake_build curl-8.11.1 \
  -DBUILD_CURL_EXE=OFF -DBUILD_TESTING=OFF -DCURL_USE_OPENSSL=ON \
  -DCURL_CA_PATH=/system/etc/security/cacerts -DCURL_CA_BUNDLE=none \
  -DCURL_DISABLE_LDAP=ON -DCURL_DISABLE_LDAPS=ON -DCURL_DISABLE_DICT=ON \
  -DCURL_DISABLE_TELNET=ON -DCURL_DISABLE_TFTP=ON -DCURL_DISABLE_POP3=ON \
  -DCURL_DISABLE_IMAP=ON -DCURL_DISABLE_SMTP=ON -DCURL_DISABLE_GOPHER=ON \
  -DCURL_DISABLE_MQTT=ON -DCURL_DISABLE_RTSP=ON -DUSE_NGHTTP2=OFF \
  -DCURL_USE_LIBSSH2=OFF -DCURL_USE_LIBPSL=OFF -DENABLE_ARES=OFF

# ---- libpng / libjpeg-turbo / freetype (gd) ----
extract libpng-1.6.44.tar.xz libpng-1.6.44
[ -f "$PREFIX/lib/libpng.a" ] || cmake_build libpng-1.6.44 \
  -DPNG_SHARED=OFF -DPNG_STATIC=ON -DPNG_TESTS=OFF -DPNG_TOOLS=OFF -DSKIP_INSTALL_PROGRAMS=ON
extract libjpeg-turbo-3.1.0.tar.gz libjpeg-turbo-3.1.0
[ -f "$PREFIX/lib/libjpeg.a" ] || cmake_build libjpeg-turbo-3.1.0 \
  -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_SIMD=OFF -DWITH_TURBOJPEG=OFF
extract freetype-2.13.3.tar.xz freetype-2.13.3
[ -f "$PREFIX/lib/libfreetype.a" ] || cmake_build freetype-2.13.3 \
  -DFT_DISABLE_HARFBUZZ=ON -DFT_DISABLE_BROTLI=ON -DFT_DISABLE_BZIP2=ON \
  -DFT_REQUIRE_ZLIB=ON -DFT_REQUIRE_PNG=ON

# ---- libzip (zip ext) ----
extract libzip-1.11.2.tar.xz libzip-1.11.2
[ -f "$PREFIX/lib/libzip.a" ] || cmake_build libzip-1.11.2 \
  -DENABLE_GNUTLS=OFF -DENABLE_OPENSSL=ON -DENABLE_BZIP2=OFF -DENABLE_LZMA=OFF \
  -DENABLE_ZSTD=OFF -DBUILD_TOOLS=OFF -DBUILD_REGRESS=OFF -DBUILD_EXAMPLES=OFF \
  -DBUILD_DOC=OFF

echo "==> dependencies done"; ls "$PREFIX/lib"/*.a

# ---- PHP ----
extract php-8.3.38.tar.xz php-8.3.38
# Bionic declares res_search/dn_expand but not res_nsearch/dn_skipname;
# configure link-tests misdetect the latter. Force the res_search path
# (dns_get_record becomes unavailable; dns_check_record still works).
if ! grep -q PHONESERVER_ANDROID_DNS php-8.3.38/ext/standard/php_dns.h; then
  python3 - <<'PYEOF'
p = "php-8.3.38/ext/standard/php_dns.h"
s = open(p).read()
s = s.replace("#define PHP_DNS_H\n", "#define PHP_DNS_H\n"
    "#ifdef __ANDROID__ /* PHONESERVER_ANDROID_DNS */\n"
    "#undef HAVE_RES_NSEARCH\n#undef HAVE_DN_SKIPNAME\n#endif\n", 1)
open(p, "w").write(s)
PYEOF
fi
# Bionic has no getdtablesize(); map it to sysconf(_SC_OPEN_MAX).
if ! grep -q PHONESERVER_ANDROID_DTABLE php-8.3.38/ext/standard/php_fopen_wrapper.c; then
  python3 - <<'PYEOF'
p = "php-8.3.38/ext/standard/php_fopen_wrapper.c"
s = open(p).read()
s = s.replace('#include "php.h"\n', '#include "php.h"\n'
    "#ifdef __ANDROID__ /* PHONESERVER_ANDROID_DTABLE */\n"
    "#define getdtablesize() ((int)sysconf(_SC_OPEN_MAX))\n#endif\n", 1)
open(p, "w").write(s)
PYEOF
fi
# dns_get_record/dns_get_mx need dn_skipname (absent in bionic): stub them
# to return false so the function table still links.
if ! grep -q PHONESERVER_ANDROID_DNS_STUB php-8.3.38/ext/standard/dns.c; then
  cat >> php-8.3.38/ext/standard/dns.c <<'CEOF'

#ifdef __ANDROID__ /* PHONESERVER_ANDROID_DNS_STUB */
PHP_FUNCTION(dns_get_record) { RETURN_FALSE; }
PHP_FUNCTION(dns_get_mx) { RETURN_FALSE; }
#endif
CEOF
fi
# PECL redis (official pecl.php.net tarball, hash pinned in src/SHA256SUMS.txt)
if [ -f "$SRC/redis-6.1.0.tgz" ]; then
  if [ ! -d php-8.3.38/ext/redis ]; then
    echo "==> adding PECL redis 6.1.0"
    tar xzf "$SRC/redis-6.1.0.tgz" -C php-8.3.38/ext
    mv php-8.3.38/ext/redis-6.1.0 php-8.3.38/ext/redis
  fi
  if ! grep -q "enable-redis" php-8.3.38/configure; then
    echo "==> buildconf (autoconf from ~/workspace/toolchains/autotools)"
    (cd php-8.3.38 && ./buildconf --force >/dev/null)
  fi
fi
cd php-8.3.38
if [ ! -f .configured-v5 ]; then
  # Cache answers for configure run-tests that cannot execute on the host.
  export ac_cv_func_fnmatch_works=yes
  export php_cv_iconv_works=yes
  export php_cv_lib_iconv=yes
  export ac_cv_c_bigendian=no
  # Bionic has no usable resolv API (res_nsearch/dn_skipname undeclared);
  # configure link-tests misdetect them. dns_get_record() will be absent.
  export ac_cv_func_res_nsearch=no
  export ac_cv_func_res_search=no
  export ac_cv_func_dn_expand=no
  export ac_cv_func_dn_skipname=no
  ./configure \
    --host=aarch64-linux-android --build=x86_64-pc-linux-gnu \
    --prefix="$PREFIX" \
    --disable-all \
    --enable-cgi --disable-cli --disable-phpdbg --disable-fpm \
    --without-pear --enable-opcache --disable-opcache-jit \
    --enable-ftp --enable-pcntl --enable-soap --enable-redis \
    --enable-bcmath --enable-calendar --enable-ctype --enable-dom \
    --enable-exif --enable-fileinfo --enable-filter --enable-gd \
    --with-jpeg="$PREFIX" --with-freetype="$PREFIX" \
    --enable-mbstring --enable-mysqlnd \
    --with-mysqli=mysqlnd --with-pdo-mysql=mysqlnd \
    --enable-pdo --with-pdo-sqlite="$PREFIX" --with-sqlite3="$PREFIX" \
    --with-curl="$PREFIX" --with-openssl="$PREFIX" --with-zlib="$PREFIX" \
    --with-zip --enable-session --enable-simplexml \
    --enable-xml --enable-xmlreader --enable-xmlwriter \
    --enable-tokenizer --enable-phar --enable-sockets --enable-posix \
    --with-iconv="$PREFIX" --with-libxml \
    --with-config-file-path=/data/local/tmp \
    CFLAGS="$CFLAGS -I$PREFIX/include" \
    LDFLAGS="-L$PREFIX/lib -Wl,-rpath,/system/lib64" \
    LIBS="-lssl -lcrypto -lxml2 -liconv -lz -lm -ldl"
  touch .configured-v5
fi
make -j"$JOBS"
cp sapi/cgi/php-cgi "$PREFIX/bin-php-cgi" 2>/dev/null || cp sapi/cgi/php-cgi "$PREFIX/php-cgi"
"$TOOLCHAIN/bin/llvm-strip" -o "$PREFIX/libphp.so" sapi/cgi/php-cgi
# OPcache is always a shared Zend extension; ship it next to libphp.so
# in nativeLibraryDir and load via zend_extension=<abs path> in php.ini.
"$TOOLCHAIN/bin/llvm-strip" -o "$PREFIX/libopcache.so" modules/opcache.so
ls -lh "$PREFIX/libopcache.so"
ls -lh "$PREFIX/libphp.so"
"$TOOLCHAIN/bin/llvm-readelf" -h "$PREFIX/libphp.so" | grep -E 'Class|Machine|Type'
"$TOOLCHAIN/bin/llvm-readelf" -d "$PREFIX/libphp.so" | grep NEEDED || true
echo "==> PHP DONE"

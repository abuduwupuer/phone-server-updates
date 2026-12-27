# Phone Server 3.0 source upgrade — work log

Base: `phone-server-source-v2.10.9.zip` (user-provided)  
Original APK reference: `phone-server-debug.apk` (user-provided)  
Upgrade policy: preserve the 2.10.9 source tree and add narrowly scoped,
reviewable hardening changes. This package is a source-stage handoff, not a
claim that a release APK has been built or device-tested.

## Changes in this source-stage package

### Payment amount parsing hardening

File: `app/src/main/java/com/phoneserver/app/core/PayWatchCore.java`

- Replaced unchecked `yuan * 100 + fen` arithmetic with
  `Math.multiplyExact` and `Math.addExact`.
- Oversized notification amounts now return `-1` instead of wrapping around
  into a different amount that could be matched to an order.
- Rejects malformed decimal forms, signed fractions, negative values, and
  non-ASCII numeric characters in this helper.
- Keeps the supported common formats (`10`, `10.5`, `10.50`, `1,234.56`, `.01`).
- Makes `dedupeKey` safe if a future caller supplies a zero or negative window;
  this avoids an avoidable divide-by-zero crash.

Tests: `tests/TestHardening.java` (15 assertions). Run with:

```bash
bash scripts/test-hardening.sh
```

Observed result in the build environment: `TestHardening: 15 assertions passed`.

## Verification status

- Changed Java core class compiled successfully with the available desktop JDK.
- Dependency-free hardening regression suite: **passed (15/15)**.
- Full existing core suite: **not completed**. The source archive omits
  `third_party/zxing/core-3.5.3.jar`; `scripts/test-core.sh` stops at compile
  time with missing `com.google.zxing` classes.
- Android APK build: **not completed**. The environment has no configured
  Android SDK 35 / build-tools 35.0.0 / JDK 17 toolchain, and the source ZIP
  intentionally omits native server binaries and several runtime assets.
- No claim of Android device, notification listener, payment callback, or
  end-to-end server validation is made.

## Remaining release blockers

1. Restore the exact declared third-party JAR dependencies (ZXing 3.5.3,
   JSch 2.28.10, XZ for Java 1.13) with their upstream checksums/licenses.
2. Provide the Android SDK platform 35 and build-tools 35.0.0, plus JDK 17.
3. Restore/rebuild all arm64 native server components and bundled runtime assets
   according to `README-OPEN-SOURCE.md` and `scripts/build-apk.sh` checksums.
4. Build, run the complete JVM suite, verify APK signature/package metadata,
   then test install/upgrade and core workflows on real Android devices.

## Important compatibility note

This source package does not replace the original installed APK and does not
change its signing key. Do not uninstall the existing app or delete its data
as part of testing. A future APK intended to install as an in-place update must
be signed with the same private release key as the installed build; the uploaded
APK's debug signing identity must be verified before any upgrade promise.

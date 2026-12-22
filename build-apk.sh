#!/usr/bin/env bash
# Manual APK build for Smart Dive (public) for environments where Gradle
# cannot download dependencies (Java TCP blocked).
# Uses kotlinc + aapt2 + d8 + zipalign + apksigner.
# The Gradle build (app/build.gradle.kts) remains the normal route.
#
# No secrets are baked into this APK: each user pastes their own free
# Gemini API key during setup. Signing: if KEYSTORE and KEYSTORE_PASS_FILE
# are set in the environment, that keystore signs the APK (password read
# from the file by apksigner, never printed); otherwise a local debug
# keystore is generated/used as a fallback.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${OUT_DIR:-$ROOT/../files}"
SDK="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-25}"
KOTLINC="${KOTLINC:-$HOME/workspace/tools/kotlinc/bin/kotlinc}"
KOTLIN_STDLIB="${KOTLIN_STDLIB:-$HOME/workspace/tools/kotlinc/lib/kotlin-stdlib.jar}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$SDK/build-tools/37.0.0"
ANDROID_JAR="$SDK/platforms/android-37/android.jar"
BUILD="$ROOT/build-manual"
GEN="$BUILD/generated"
CLASSES="$BUILD/classes"
DEX="$BUILD/dex"
VERSION_CODE=24
VERSION_NAME="0.10.1-public"
PACKAGE="inc.fun.smartdive.app"

rm -rf "$BUILD"
mkdir -p "$GEN" "$CLASSES" "$DEX" "$OUT_DIR"

# Resources + manifest -> unsigned APK and R.java.
# aapt2 needs a manifest package attribute; AGP forbids it in source, so the
# manual build injects it into a temp copy (R stays in inc.fun.joyride, the
# APK package is renamed to inc.fun.smartdive.app below; component class
# names in the manifest are fully qualified, so they are unaffected).
sed 's|<manifest |<manifest package="inc.fun.joyride" |' \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/resources.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$BUILD/AndroidManifest.xml" \
  --rename-manifest-package "$PACKAGE" \
  --java "$GEN" \
  --min-sdk-version 33 \
  --target-sdk-version 37 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  "$BUILD/resources.zip"

# Generated BuildConfig: version identity only, no credentials of any kind.
mkdir -p "$GEN/inc/fun/joyride"
cat > "$GEN/inc/fun/joyride/BuildConfig.java" <<EOF
package inc.fun.joyride;
public final class BuildConfig {
  public static final boolean DEBUG = false;
  public static final String APPLICATION_ID = "$PACKAGE";
  public static final String BUILD_TYPE = "public";
  public static final int VERSION_CODE = $VERSION_CODE;
  public static final String VERSION_NAME = "$VERSION_NAME";
}
EOF

# Java sources (R, BuildConfig) first, then Kotlin against them.
find "$GEN" -name '*.java' > "$BUILD/java-sources.txt"
javac --release 17 -classpath "$ANDROID_JAR" -d "$CLASSES" @"$BUILD/java-sources.txt"

find "$ROOT/app/src/main/java" "$ROOT/kernel/service/src" -name '*.kt' > "$BUILD/kotlin-sources.txt"
"$KOTLINC" -classpath "$ANDROID_JAR:$CLASSES" -jvm-target 17 -d "$CLASSES" @"$BUILD/kotlin-sources.txt"

# DEX (app classes + Kotlin stdlib), package, align, sign.
find "$CLASSES" -name '*.class' > "$BUILD/classes.txt"
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 33 --output "$DEX" @"$BUILD/classes.txt" "$KOTLIN_STDLIB"
(cd "$DEX" && zip -q "$BUILD/unsigned.apk" classes*.dex)
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

if [ -n "${KEYSTORE:-}" ] && [ -n "${KEYSTORE_PASS_FILE:-}" ]; then
  # Release signing supplied by the caller; passwords stay in files.
  KEY_PASS_FILE="${KEY_PASS_FILE:-$KEYSTORE_PASS_FILE}"
  SIGN_ARGS=(--ks "$KEYSTORE" --ks-pass "file:$KEYSTORE_PASS_FILE"
             --key-pass "file:$KEY_PASS_FILE")
  if [ -n "${KEY_ALIAS:-}" ]; then
    SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS")
  fi
  echo "Signing with supplied keystore"
else
  KEYSTORE="$ROOT/../debug.keystore"
  if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
      -alias smartdive -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Smart Dive Debug" >/dev/null 2>&1
  fi
  SIGN_ARGS=(--ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android)
  echo "Signing with debug keystore (fallback)"
fi
"$BUILD_TOOLS/apksigner" sign "${SIGN_ARGS[@]}" \
  --out "$OUT_DIR/SmartDive.apk" "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" verify "$OUT_DIR/SmartDive.apk"
echo "APK: $OUT_DIR/SmartDive.apk"

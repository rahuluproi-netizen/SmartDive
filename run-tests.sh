#!/usr/bin/env bash
# JVM unit tests via kotlinc + JUnit (no Gradle downloads needed).
# Compiles app + kernel + tests against android.jar (stub) and runs
# JUnitCore over every *Test class found in the test sources.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-25}"
KOTLINC="${KOTLINC:-$HOME/workspace/tools/kotlinc/bin/kotlinc}"
TEST_JARS="${TEST_JARS:-$HOME/workspace/tools/test-jars}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$SDK/build-tools/37.0.0"
ANDROID_JAR="$SDK/platforms/android-37/android.jar"
BUILD="$ROOT/build-tests"
GEN="$BUILD/generated"
CLASSES="$BUILD/classes"

rm -rf "$BUILD"
mkdir -p "$GEN" "$CLASSES"

# R.java + BuildConfig, same as build-apk.sh.
sed 's|<manifest |<manifest package="inc.fun.joyride" |' \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/resources.zip"
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$BUILD/AndroidManifest.xml" \
  --rename-manifest-package inc.fun.smartdive.app \
  --java "$GEN" \
  --min-sdk-version 33 \
  --target-sdk-version 37 \
  --version-code 24 \
  --version-name 0.10.1-public \
  "$BUILD/resources.zip"
mkdir -p "$GEN/inc/fun/joyride"
cat > "$GEN/inc/fun/joyride/BuildConfig.java" <<'EOF'
package inc.fun.joyride;
public final class BuildConfig {
  public static final boolean DEBUG = true;
  public static final String APPLICATION_ID = "inc.fun.smartdive.app";
  public static final String BUILD_TYPE = "public";
  public static final int VERSION_CODE = 24;
  public static final String VERSION_NAME = "0.10.1-public";
}
EOF
find "$GEN" -name '*.java' > "$BUILD/java-sources.txt"
javac --release 17 -classpath "$ANDROID_JAR" -d "$CLASSES" @"$BUILD/java-sources.txt"

CP="$ANDROID_JAR:$CLASSES:$TEST_JARS/junit-4.13.2.jar:$TEST_JARS/hamcrest-core-1.3.jar:$TEST_JARS/json-20250517.jar"
find "$ROOT/app/src/main/java" "$ROOT/kernel/service/src" \
     "$ROOT/app/src/test/java" -name '*.kt' > "$BUILD/kotlin-sources.txt"
"$KOTLINC" -classpath "$CP" -jvm-target 17 -d "$CLASSES" @"$BUILD/kotlin-sources.txt"

# Discover top-level *Test classes from the compiled output.
TEST_CLASSES=$(cd "$CLASSES" && find inc -name '*Test.class' ! -name '*$*' \
  | sed 's|/|.|g; s|\.class$||' | sort)
echo "Test classes:"
echo "$TEST_CLASSES"
# shellcheck disable=SC2086
java -classpath "$CLASSES:$TEST_JARS/junit-4.13.2.jar:$TEST_JARS/hamcrest-core-1.3.jar:$TEST_JARS/json-20250517.jar:$HOME/workspace/tools/kotlinc/lib/kotlin-stdlib.jar:$ANDROID_JAR" \
  org.junit.runner.JUnitCore $TEST_CLASSES

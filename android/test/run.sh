#!/usr/bin/env bash
# 纯 JVM 逻辑自测：不依赖安卓运行时，只跑「联网状态判定」和「初始节点解析」两块最容易出 bug 的逻辑。
# 需要先跑过 build.sh（要 build/classes 和 android.jar）。
set -euo pipefail
SDK=${SDK:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}
JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-amd64}
AJAR="$SDK/platforms/android-34/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"

cd "$(dirname "$0")/.."
rm -rf build/test && mkdir -p build/test
javac -nowarn -encoding UTF-8 -classpath "build/classes:$AJAR" -d build/test test/*.java
java -Dfile.encoding=UTF-8 -classpath "build/test:build/classes:$AJAR" LinkStateTest
java -Dfile.encoding=UTF-8 -classpath "build/test:build/classes:$AJAR" PeerParseTest
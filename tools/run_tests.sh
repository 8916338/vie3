#!/usr/bin/env bash
# ============================================================================
# 单元测试入口（不依赖 Gradle）
#
#   bash tools/run_tests.sh
#
# 做的事：
#   1. 找 Android SDK 与 platform 的 android.jar（编译期当 bootclasspath，运行期当 stub）
#   2. 找 JUnit4 + Hamcrest；本机没有就下载到 .testlibs/（只在测试时需要）
#      别放 build/ 下——build.sh 第一步就 rm -rf build，jar 会被一起删掉
#   3. 确保 build/classes 存在 —— 没有就先跑一次 build.sh（R.java、Config.java 都在那一步生成）
#   4. 编译 src/test/java，用 JUnitCore 跑全部 @Test
#
# 退出码 0 = 全绿，非 0 = 有失败（CI 会因此挂掉）。
# ============================================================================
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

JUNIT_VER="4.13.2"
HAMCREST_VER="1.3"

say() { echo "==> $*"; }

# ---------------------------------------------------------------- SDK
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  for d in /usr/local/lib/android/sdk /opt/android-sdk /root/sdk "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
    if [ -n "$d" ] && [ -d "$d" ]; then SDK="$d"; break; fi
  done
fi
[ -n "$SDK" ] && [ -d "$SDK" ] || { echo "!! 找不到 Android SDK，请设置 ANDROID_HOME"; exit 1; }
export ANDROID_HOME="$SDK"

PLATFORM="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)"
[ -n "$PLATFORM" ] && [ -f "$PLATFORM" ] || { echo "!! 找不到 android.jar（$SDK/platforms/android-*/）"; exit 1; }
say "SDK: $SDK"
say "android.jar: $PLATFORM"

# ---------------------------------------------------------------- JUnit
TL="$ROOT/.testlibs"
mkdir -p "$TL"

fetch() {
  # $1 目标文件  $2 URL
  local out="$1" url="$2"
  [ -s "$out" ] && return 0
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL --retry 2 -o "$out.part" "$url" && mv "$out.part" "$out" && return 0
  elif command -v wget >/dev/null 2>&1; then
    wget -q -O "$out.part" "$url" && mv "$out.part" "$out" && return 0
  fi
  rm -f "$out.part"
  return 1
}

pick_jar() {
  # 依次尝试：显式变量 → libs/ → .testlibs/ → 下载
  # $1 名字前缀（junit / hamcrest-core）  $2 版本  $3 下载地址  $4 显式路径
  local name="$1" ver="$2" url="$3" explicit="$4"
  if [ -n "$explicit" ] && [ -f "$explicit" ]; then echo "$explicit"; return 0; fi
  local hit
  hit="$(ls "$ROOT"/libs/"$name"*.jar 2>/dev/null | head -n 1 || true)"
  if [ -n "$hit" ]; then echo "$hit"; return 0; fi
  hit="$(ls "$TL/$name"*.jar 2>/dev/null | head -n 1 || true)"
  if [ -n "$hit" ]; then echo "$hit"; return 0; fi
  local dest="$TL/${name}-${ver}.jar"
  if fetch "$dest" "$url"; then echo "$dest"; return 0; fi
  return 1
}

JUNIT_JAR="$(pick_jar junit "$JUNIT_VER" \
  "https://repo1.maven.org/maven2/junit/junit/${JUNIT_VER}/junit-${JUNIT_VER}.jar" \
  "${JUNIT_JAR:-}")" || {
  echo "!! 找不到 junit-${JUNIT_VER}.jar，且下载失败。"
  echo "   离线环境请把它放到 libs/ 或 .testlibs/。"
  exit 1
}
HAMCREST_JAR="$(pick_jar hamcrest-core "$HAMCREST_VER" \
  "https://repo1.maven.org/maven2/org/hamcrest/hamcrest-core/${HAMCREST_VER}/hamcrest-core-${HAMCREST_VER}.jar" \
  "${HAMCREST_JAR:-}")" || {
  echo "!! 找不到 hamcrest-core-${HAMCREST_VER}.jar，且下载失败。"
  exit 1
}
say "junit: $(basename "$JUNIT_JAR")   hamcrest: $(basename "$HAMCREST_JAR")"

# ---------------------------------------------------------------- 编译产物
if [ ! -d "$ROOT/build/classes/com/shanqiu/app" ]; then
  say "build/classes 还没有，先跑一次 build.sh"
  ANDROID_HOME="$SDK" bash "$ROOT/build.sh" >/dev/null
fi
[ -d "$ROOT/build/classes/com/shanqiu/app" ] || { echo "!! build/classes 缺失，构建失败？"; exit 1; }

# ---------------------------------------------------------------- 编译测试
OUT="$ROOT/build/testclasses"
rm -rf "$OUT"
mkdir -p "$OUT"

say "编译 src/test/java"
javac -encoding UTF-8 -nowarn -source 8 -target 8 \
  -bootclasspath "$PLATFORM" \
  -cp "$ROOT/build/classes:$JUNIT_JAR:$HAMCREST_JAR" \
  -d "$OUT" \
  $(find "$ROOT/src/test/java" -name '*.java')

# 收集测试类：只认文件名以 Test 结尾的
CLASSES=()
while IFS= read -r f; do
  rel="${f#"$ROOT/src/test/java/"}"
  cls="${rel%.java}"
  CLASSES+=("${cls//\//.}")
done < <(find "$ROOT/src/test/java" -name '*Test.java' | sort)

[ ${#CLASSES[@]} -gt 0 ] || { echo "!! src/test 下没有 *Test.java"; exit 1; }
say "运行 ${#CLASSES[@]} 个测试类"

java -cp "$OUT:$ROOT/build/classes:$JUNIT_JAR:$HAMCREST_JAR:$PLATFORM" \
  org.junit.runner.JUnitCore "${CLASSES[@]}"

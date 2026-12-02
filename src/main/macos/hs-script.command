#!/bin/bash
# Hearthstone-Script macOS 启动器（对应 Windows 的 hs-script.bat / hs-script.exe）
# 双击即可在“终端”中运行；也被开机自启（~/Library/LaunchAgents）调用。
#
# 环境变量：
#   HS_JAVA       指定 java 可执行文件
#   HS_JAVA_OPTS  追加的 JVM 参数
set -euo pipefail

MINIMUM_JDK_VERSION=25
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$APP_DIR"

java_major() {
    "$1" -XshowSettings:properties -version 2>&1 | awk -F' = ' '/java.specification.version/ {print $2; exit}'
}

usable_java() {
    [[ -x "$1" ]] || return 1
    local v
    v="$(java_major "$1")"
    v="${v%%.*}" # "1.8" -> "1"
    [[ "$v" =~ ^[0-9]+$ && "$v" -ge "$MINIMUM_JDK_VERSION" ]]
}

find_java() {
    local candidates=()
    [[ -n "${HS_JAVA:-}" ]] && candidates+=("$HS_JAVA")
    [[ -n "${JAVA_HOME:-}" ]] && candidates+=("$JAVA_HOME/bin/java")
    local home
    if home="$(/usr/libexec/java_home -v "${MINIMUM_JDK_VERSION}+" 2>/dev/null)"; then
        candidates+=("$home/bin/java")
    fi
    # Homebrew 的 openjdk 默认不注册到 java_home
    for prefix in /opt/homebrew /usr/local; do
        candidates+=("$prefix/opt/openjdk@${MINIMUM_JDK_VERSION}/bin/java" "$prefix/opt/openjdk/bin/java")
    done
    candidates+=("$(command -v java 2>/dev/null || true)")
    for c in "${candidates[@]}"; do
        if usable_java "$c"; then
            echo "$c"
            return 0
        fi
    done
    return 1
}

if ! JAVA="$(find_java)"; then
    echo "[ERROR] 需要 JDK ${MINIMUM_JDK_VERSION} 或更高版本，可通过 Homebrew 安装：brew install openjdk@${MINIMUM_JDK_VERSION}" >&2
    if [[ -t 0 ]]; then read -r -p "按回车键退出..." _; fi
    exit 1
fi

# 使用最新的主程序 jar
JAR="$(ls -t "$APP_DIR"/hs-script_*.jar 2>/dev/null | head -n 1 || true)"
if [[ -z "$JAR" ]]; then
    echo "[ERROR] 未在 $APP_DIR 找到 hs-script_*.jar" >&2
    exit 1
fi

if [[ ! -f "$APP_DIR/lib/libhs_macos.dylib" ]]; then
    echo "[ERROR] 缺少 lib/libhs_macos.dylib，请使用 scripts/build-macos.sh 构建" >&2
    exit 1
fi

# 从网上下载的 zip 解压后会带隔离属性，导致原生库无法加载
xattr -dr com.apple.quarantine "$APP_DIR/lib" 2>/dev/null || true

echo "使用 Java: $JAVA ($(java_major "$JAVA"))"
# shellcheck disable=SC2086
exec "$JAVA" \
    -Dfile.encoding=UTF-8 \
    -Djna.library.path="$APP_DIR/lib" \
    --enable-native-access=ALL-UNNAMED \
    -Xdock:name=hs-script \
    -Xdock:icon="$APP_DIR/resources/img/favicon.png" \
    ${HS_JAVA_OPTS:-} \
    -jar "$JAR" "$@"

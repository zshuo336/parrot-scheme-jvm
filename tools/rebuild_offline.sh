#!/usr/bin/env bash
set -eu -o pipefail
kit=$(cd "$(dirname "$0")" && pwd)
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ] || { [ "$#" -eq 2 ] && [ "$2" != --sdk ]; }; then
    echo '用法：bash rebuild.sh <新的输出目录> [--sdk]' >&2
    exit 2
fi
phase=verify
if [ "${2:-}" = --sdk ]; then
    phase=install
    command -v python3 >/dev/null
fi
mkdir -- "$1"
out=$(cd "$1" && pwd)
if command -v sha256sum >/dev/null; then
    checksum=(sha256sum)
else
    checksum=(shasum -a 256)
fi
cd "$kit"
"${checksum[@]}" -c SHA256SUMS > "$out/inputs.log"
cp -R repository "$out/repository"
tar -xzf parrot-scheme-jvm-source.tar.gz -C "$out"
cd "$out/parrot-scheme-jvm"
export MAVEN_SKIP_RC=true
export TZ=UTC
mvn -version > "$out/toolchain.txt"
java -version 2>> "$out/toolchain.txt"
mvn -B -ntp -o -gs "$kit/settings.xml" -s "$kit/settings.xml" \
    "-Dmaven.repo.local=$out/repository" clean "$phase" > "$out/maven.log" 2>&1 || {
    tail -40 "$out/maven.log" >&2
    exit 1
}
cli=$(ls cli/target/parrot-scheme-jvm-cli-*.jar)
java -jar "$cli" examples/tail-sum-display.ss > "$out/tail-sum.txt"
printf 'Hello World\n5000050000\n' | cmp - "$out/tail-sum.txt"
"${checksum[@]}" core/target/parrot-scheme-jvm-*.jar "$cli" > "$out/rebuilt.sha256"
if "${checksum[@]}" -c "$kit/published-jars.sha256" > "$out/byte-comparison.txt"; then
    same_jars=true
    echo '构建、测试、CLI 运行及发布 JAR 字节比对通过。'
else
    same_jars=false
    echo '构建、测试及 CLI 运行通过。复建 JAR 与发布字节有差异，详见 byte-comparison.txt。'
fi
if [ "$phase" = install ]; then
    python3 -B tools/package_sdk.py "$out/parrot-scheme-jvm-sdk.zip" --offline \
        --repository "$out/repository" > "$out/sdk-package.log" 2>&1 || {
        tail -40 "$out/sdk-package.log" >&2
        exit 1
    }
    cd "$out"
    if "${checksum[@]}" -c "$kit/published-sdk.sha256" > sdk-byte-comparison.txt; then
        echo '完整 SDK ZIP 与发行包逐字节一致。'
    elif [ "$same_jars" = true ]; then
        echo '两个 JAR 均与发行版一致，但 SDK ZIP 不一致，见 sdk-byte-comparison.txt。' >&2
        exit 1
    else
        echo '已生成 SDK，当前工具链的制品与发行版存在字节差异，见 sdk-byte-comparison.txt。'
    fi
fi

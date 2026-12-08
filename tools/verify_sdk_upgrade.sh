#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    echo "用法: bash tools/verify_sdk_upgrade.sh 旧版SDK或发布目录 新版SDK或发布目录 新的证据目录" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/.." && pwd -P)
source="$root/testkit/java/parrot/lang/scheme/testkit/SdkUpgradeClient.java"
mkdir "$3"
out=$(cd "$3" && pwd -P)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
work=$(cd "$work" && pwd -P)
if command -v sha256sum >/dev/null; then sum=(sha256sum); else sum=(shasum -a 256); fi
mkdir "$out/data" "$work/classes"
unpack_sdk() {
    local input=$1 stage=$2
    if [[ "$input" != /* ]]; then input="$PWD/$input"; fi
    if [[ -d "$input" ]]; then
        (cd "$input" && "${sum[@]}" -c SHA256SUMS) > "$out/$stage-release.txt"
        input="$input/parrot-scheme-jvm-sdk.zip"
    fi
    "${sum[@]}" "$input" > "$out/$stage-zip.sha256"
    mkdir "$work/$stage"
    (cd "$work/$stage" && jar xf "$input" && "${sum[@]}" -c SHA256SUMS) > "$out/$stage-sdk.txt"
}
unpack_sdk "$1" old
unpack_sdk "$2" current
cd "$work"
java -version 2> "$out/java.txt"
javac --release 11 -encoding UTF-8 -cp 'old/lib/*' -d classes "$source"
class=parrot/lang/scheme/testkit/SdkUpgradeClient
"${sum[@]}" "classes/$class.class" > "$out/client.sha256"
nonce=$(basename "$work" | tr -cd 'A-Za-z0-9_-')
stage=0
for version in old current old; do
    stage=$((stage+1))
    jars=("$work/$version"/lib/parrot-scheme-jvm-*.jar)
    [[ ${#jars[@]} == 1 && -f "${jars[0]}" ]]
    "${sum[@]}" "${jars[0]}" > "$out/stage-$stage.sha256"
    java -cp "classes:$version/lib/*" parrot.lang.scheme.testkit.SdkUpgradeClient \
        "${jars[0]}" "$out/data" "$stage" "$nonce" > "$out/stage-$stage.txt"
    "${sum[@]}" -c "$out/client.sha256"
    cmp "$out/data/state-$stage.ss" <(printf '%s' "$(cat "$out/stage-$stage.txt")")
done

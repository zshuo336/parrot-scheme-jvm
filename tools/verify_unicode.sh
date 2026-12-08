#!/usr/bin/env bash
set -eu -o pipefail
if [ "$#" -ne 3 ]; then
    echo '用法：bash verify_unicode.sh <已生成的输入目录> <CLI JAR> <新的结果目录>' >&2
    exit 2
fi
inputs=$(cd "$1" && pwd)
jar=$(cd "$(dirname "$2")" && pwd)/$(basename "$2")
probes=$(cd "$(dirname "$0")/../testkit/unicode" && pwd)
mkdir -- "$3"
out=$(cd "$3" && pwd)
if command -v sha256sum >/dev/null; then checksum=(sha256sum); else checksum=(shasum -a 256); fi
(cd "$inputs" && "${checksum[@]}" -c SHA256SUMS) > "$out/inputs.log"
"${checksum[@]}" "$jar" "$inputs/SHA256SUMS" "$probes"/*.java > "$out/input-hashes.txt"
java -version 2> "$out/java.txt"
mkdir "$out/classes"
javac --release 11 -encoding UTF-8 -cp "$jar" -d "$out/classes" "$probes"/Unicode*Probe.java
probe() {
    name=$1
    shift
    java -Xmx256m -cp "$out/classes:$jar" "parrot.lang.scheme.Unicode${name}Probe" "$@" \
        > "$out/$name.stdout" 2> "$out/$name.stderr"
    test ! -s "$out/$name.stderr"
    cmp "$inputs/$name.expected" "$out/$name.stdout"
}
probe Scalar "$inputs/scalars.bin"
java -Xmx256m -cp "$out/classes:$jar" parrot.lang.scheme.UnicodeReaderProbe "$inputs/scalars.bin" \
    > "$out/Reader.stdout" 2> "$out/Reader.stderr"
test ! -s "$out/Reader.stderr"
probe Normalization "$inputs/NormalizationTest.txt" "$inputs/scalars.bin"
probe Casing "$inputs/casing.bin"
probe Words "$inputs/words.bin"
mkdir "$out/public"
for source in "$inputs"/public/*.ss; do
    name=$(basename "$source" .ss)
    java -Xmx128m -jar "$jar" "$source" > "$out/public/$name.stdout" 2> "$out/public/$name.stderr"
    test ! -s "$out/public/$name.stderr"
    cmp "${source%.ss}.expected" "$out/public/$name.stdout"
done
"${checksum[@]}" -c "$out/input-hashes.txt" > "$out/final-inputs.log"

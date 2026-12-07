#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail

web=$(cd "$(dirname "$0")" && pwd)
build=${JSETTLERS_WEB_BUILD:-"$web/.runtime"}
version=2.6.10
filename="jsettlers-$version-full.jar"
jar=${JSETTLERS_JAR:-"$build/$filename"}
checksum=88d31577d12242cccf5b44ba378ec70a8ac51fac1359d89ed471c1e0068c2844

if ! command -v java >/dev/null || ! command -v javac >/dev/null; then
    echo "Install a JDK (11 or newer) and make java and javac available on PATH." >&2
    exit 1
fi

sha256() {
    if command -v shasum >/dev/null; then shasum -a 256 < "$1"; else sha256sum < "$1"; fi
}

verify() {
    local actual
    actual=$(sha256 "$1")
    if [[ "${actual%% *}" != "$checksum" ]]; then
        echo "Expected the official JSettlers2 $version full JAR at $1" >&2
        exit 1
    fi
}

mkdir -p "$build/classes"
if [[ ! -f "$jar" && -z "${JSETTLERS_JAR:-}" ]]; then
    download=$(mktemp "$build/.jsettlers-download.XXXXXX")
    trap 'rm -f "$download"' EXIT
    curl -fL "https://github.com/jdmonin/JSettlers2/releases/download/release-$version/$filename" -o "$download"
    verify "$download"
    mv "$download" "$jar"
fi
verify "$jar"

classpath="$jar${JSETTLERS_EXTRA_CLASSPATH:+:$JSETTLERS_EXTRA_CLASSPATH}"
tabletop=false
java_options=()
app_options=()
for arg in "$@"; do
    case "$arg" in
        --tabletop|-Djsettlers.tabletopPractice=true) tabletop=true ;;
        --smoke) app_options+=(--smoke) ;;
        *) java_options+=("$arg") ;;
    esac
done
if [[ "$tabletop" == true ]]; then
    overlay="$build/tabletop.jar"
    "${CATAN_PYTHON:-python3}" "$web/../tabletop/build-overlay.py" "$jar" "$overlay"
    classpath="$overlay:$classpath"
    java_options+=(-Djsettlers.tabletopPractice=true)
fi
javac --release 11 -encoding UTF-8 -cp "$classpath" -d "$build/classes" "$web"/java/soc/web/*.java

exec java -Djsettlers.web.assets="$web/public" \
    -Djsettlers.web.bind="${JSETTLERS_WEB_BIND:-127.0.0.1}" \
    -Djsettlers.web.port="${JSETTLERS_WEB_PORT:-8765}" \
    -Djsettlers.web.open="${JSETTLERS_WEB_OPEN:-true}" \
    -Djsettlers.bots.start3p="${JSETTLERS_BOTS:-}" \
    "${java_options[@]+"${java_options[@]}"}" -cp "$build/classes:$classpath" soc.web.WebServer \
    "${app_options[@]+"${app_options[@]}"}"

#!/usr/bin/env sh
set -eu
jar="$(dirname "$0")/CocoHeart-26.3-dev.jar"
if [ "$#" -eq 0 ]; then
    cd "$(dirname "$0")"
    jar=CocoHeart-26.3-dev.jar
fi
exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar "$jar" --diagnose "$@"

#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar CocoHeart-26.3-dev.jar --check

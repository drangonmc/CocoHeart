#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
if [ -f CocoHeart-jvm.args ]; then
    set -- @CocoHeart-jvm.args "$@"
fi
exec java "$@" -jar CocoHeart-26.3-dev.jar --nogui

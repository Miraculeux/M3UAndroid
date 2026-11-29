#!/bin/sh
set -eu

label=com.m3u.tv.playlist-server
host=192.168.50.11
port=47863
url="http://$host:$port/iptv-v1.zip"
assets=$(cd "$(dirname "$0")/../app/tv/src/main/assets" && pwd)
state="$HOME/Library/Caches/$label"
public="$state/public"
case "${1:-}" in
    start)
        umask 077
        mkdir -p "$public"
        stage=$(mktemp -d "$state/build.XXXXXX")
        trap 'rm -f "$stage/iptv-v1.zip"; rmdir "$stage"' EXIT
        (cd "$assets" && /usr/bin/zip -q -MM "$stage/iptv-v1.zip" \
            favorites.txt iptv.m3u iptv-4k-low.m3u iptv-4k.m3u)
        mv "$stage/iptv-v1.zip" "$public/iptv-v1.zip"
        if ! launchctl list "$label" >/dev/null 2>&1; then
            launchctl submit -l "$label" -e "$state/server.log" -- \
                /usr/bin/python3 -m http.server "$port" --bind "$host" --directory "$public"
        fi
        for wait in 1 2 3 4 5; do
            if curl --noproxy '*' -fsS --max-time 2 "$url" -o "$stage/check.zip" 2>/dev/null &&
                cmp -s "$public/iptv-v1.zip" "$stage/check.zip"; then
                rm -f "$stage/check.zip"
                echo "$url"
                exit 0
            fi
            rm -f "$stage/check.zip"
            sleep 1
        done
        echo "Playlist service unavailable at $url; check $state/server.log" >&2
        exit 1
        ;;
    stop)
        launchctl remove "$label"
        ;;
    *)
        echo "Usage: $0 start|stop" >&2
        exit 2
        ;;
esac

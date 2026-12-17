#!/usr/bin/env bash
set -euo pipefail
umask 077

upload_name=${1:-}
port=${2:-}
if [[ ! "$upload_name" =~ ^slidebranch-cloud-[0-9]+-[0-9]+\.upload$ || ! "$port" =~ ^[1-9][0-9]{0,4}$ ]] ||
    (( port > 65535 )); then
    echo 'Invalid release filename or health check port.' >&2
    exit 1
fi

upload="$HOME/$upload_name"
install_dir="$HOME/.local/lib/slidebranch-cloud"
jar="$install_dir/slidebranch-cloud.jar"
service=slidebranch-cloud.service
health_url="http://127.0.0.1:$port/api/gallery"

mkdir -p -- "$install_dir"
release=$(mktemp -d "$install_dir/.deploy.XXXXXX")

cleanup() {
    rm -f -- "$upload" "$release/new.jar" "$release/previous.jar"
    rmdir -- "$release"
}
trap cleanup EXIT

exec 9>"$install_dir/deploy.lock"
flock -w 60 9

if [[ ! -s "$upload" ]]; then
    echo 'The uploaded JAR is missing or empty.' >&2
    exit 1
fi

check_health() {
    for attempt in {1..30}; do
        if systemctl --user is-active --quiet "$service" &&
            curl --fail --silent --max-time 2 --noproxy '*' "$health_url" >/dev/null; then
            return 0
        fi
        sleep 1
    done
    return 1
}

restart_and_check() {
    systemctl --user reset-failed "$service" 2>/dev/null || true
    systemctl --user restart "$service" && check_health
}

cp -- "$upload" "$release/new.jar"
if [[ -f "$jar" ]]; then
    cp -- "$jar" "$release/previous.jar"
fi
mv -f -- "$release/new.jar" "$jar"

if restart_and_check; then
    echo 'Cloud service is healthy.'
    exit 0
fi

echo 'New release did not become healthy.' >&2
if [[ -f "$release/previous.jar" ]]; then
    mv -f -- "$release/previous.jar" "$jar"
    if restart_and_check; then
        echo 'Restored the previous release.' >&2
    else
        echo 'The previous release was restored but did not become healthy.' >&2
    fi
else
    systemctl --user stop "$service" || true
    rm -f -- "$jar"
fi
exit 1

#!/usr/bin/env bash
# Runs a command in a headless gamescope session on the real GPU, so that no window opens on the desktop.
# Usage: nix-shell --run 'scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation'
set -euo pipefail

status_file=$(mktemp)
trap 'rm -f "$status_file"' EXIT

# SDL would otherwise pick the desktop's Wayland session over gamescope's own X server.
env -u WAYLAND_DISPLAY gamescope --backend headless -W "${WIDTH:-1280}" -H "${HEIGHT:-720}" -- \
    env -u WAYLAND_DISPLAY SDL_VIDEO_DRIVER=x11 sh -c '"$@"; echo $? > "'"$status_file"'"' sh "$@"

exit "$(cat "$status_file" 2>/dev/null || echo 1)"

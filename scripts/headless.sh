#!/usr/bin/env bash
# Runs a command in a headless gamescope session on the real GPU, so that no window opens on the desktop.
# Usage: nix-shell --run 'scripts/headless.sh ./gradlew runClientGameTest -Psunflower.validation'
set -euo pipefail

status_file=$(mktemp)
trap 'rm -f "$status_file"' EXIT

# RT_HDR=1 has gamescope take HDR10 swapchains through its Vulkan layer, whatever display the machine has. The game
# test reads the variable too, to know what to expect.
options=()
client_env=()
if [[ ${RT_HDR:-0} == 1 ]]; then
    options+=(--hdr-enabled --hdr-debug-force-support)
    client_env+=(ENABLE_GAMESCOPE_WSI=1 GAMESCOPE_WSI_MIN_IMAGE_COUNT=4 GAMESCOPE_WSI_ENSURE_MIN_IMAGE_COUNT=1
        "VK_ADD_IMPLICIT_LAYER_PATH=$RT_GAMESCOPE_WSI${VK_ADD_IMPLICIT_LAYER_PATH:+:$VK_ADD_IMPLICIT_LAYER_PATH}")
fi

# RT_SOFTWARE=1 has the game render with Mesa's software driver on the CPU, which shows what only works on the driver of
# the GPU at hand. Gamescope stays on the GPU.
if [[ ${RT_SOFTWARE:-0} == 1 ]]; then
    client_env+=("VK_DRIVER_FILES=$RT_SOFTWARE_DRIVER")
fi

# SDL would otherwise pick the desktop's Wayland session over gamescope's own X server.
env -u WAYLAND_DISPLAY gamescope --backend headless "${options[@]}" -W "${WIDTH:-1280}" -H "${HEIGHT:-720}" -- \
    env -u WAYLAND_DISPLAY SDL_VIDEO_DRIVER=x11 "${client_env[@]}" sh -c '"$@"; echo $? > "'"$status_file"'"' sh "$@"

exit "$(cat "$status_file" 2>/dev/null || echo 1)"

#!/usr/bin/env nix-shell
#!nix-shell -i bash -p xwin lld llvm curl
# Links NVIDIA NGX for Windows from the DLSS SDK 310.9.16 into nvsdk_ngx.dll, on Linux, and puts it with NVIDIA's DLSS
# DLLs into one folder, whose files a Windows player copies into the game's sunflower/natives folder.
#
# NVIDIA ships the NGX entry points only as a static library. lld-link turns it, unchanged, into a DLL that exports
# them; xwin fetches the Microsoft C runtime and Windows import libraries it needs. The library with the static C
# runtime (nvsdk_ngx_s.lib) is used, so the DLL imports only kernel32, advapi32 and user32 and needs no Visual C++
# redistributable.
#
# Running it accepts Microsoft's licence for the Visual Studio build tools and Windows SDK (xwin --accept-license),
# and NVIDIA's DLSS licence; neither allows passing the files on by themselves.
#
# Usage: scripts/link-ngx-windows.sh [output folder, default build/ngx-windows]
# XWIN_CACHE picks where xwin keeps its download (about 2 GB), default ~/.cache/sunflower-xwin.
#
# Without Linux, the same link in a Visual Studio x64 developer prompt, with ngx.def as written below:
#   link /dll /machine:x64 /def:ngx.def /out:nvsdk_ngx.dll nvsdk_ngx_s.lib kernel32.lib advapi32.lib user32.lib
set -euo pipefail

version=310.9.16
sdk="https://raw.githubusercontent.com/NVIDIA/DLSS/v$version"
out=$(realpath -m "${1:-build/ngx-windows}")
cache="${XWIN_CACHE:-$HOME/.cache/sunflower-xwin}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# SDK path, then its SHA-256.
files=(
    "lib/Windows_x86_64/x64/nvsdk_ngx_s.lib 7b9a5239c1145af5f645ab472aa066f9ea79db36ac819562312aae69d65f3765"
    "lib/Windows_x86_64/rel/nvngx_dlss.dll d00b5b0ab29c3ca101b70c3a5ecb3a01b7ef33766a3383a28a18623083e6123e"
    "lib/Windows_x86_64/rel/nvngx_dlssg.dll 8d59d49b36410dd6b62fef2503a5871d347415bd85d943fa0848563a95dd50c7"
    "LICENSE.txt d4216e39ebef5f9b50a6712ebb37beeb5379862a67733a9999c651f21592aaf0"
)
for entry in "${files[@]}"; do
    read -r path hash <<<"$entry"
    curl -fsSL --retry 3 -o "$work/$(basename "$path")" "$sdk/$path"
    echo "$hash  $work/$(basename "$path")" | sha256sum -c --quiet
done

# Pinned, so the same runtime is linked every time.
xwin --accept-license --cache-dir "$cache" --crt-version 14.44.17.14 --sdk-version 10.0.26100 --log-level warn \
    splat --output "$cache/splat"

# The Vulkan and parameter functions; NVIDIA marks not all of them for export, so a .def names them.
{
    echo "LIBRARY nvsdk_ngx"
    echo "EXPORTS"
    llvm-nm --defined-only "$work/nvsdk_ngx_s.lib" 2>/dev/null \
        | awk '$2 == "T" && $3 ~ /^NVSDK_NGX_(VULKAN|Parameter)_/ && $3 !~ /D3d1[12]Resource$/ { print "    " $3 }' \
        | sort -u
} >"$work/ngx.def"

lld-link /dll /machine:x64 /def:"$work/ngx.def" /out:"$work/nvsdk_ngx.dll" \
    /libpath:"$cache/splat/crt/lib/x86_64" /libpath:"$cache/splat/sdk/lib/um/x86_64" \
    /libpath:"$cache/splat/sdk/lib/ucrt/x86_64" \
    "$work/nvsdk_ngx_s.lib" libcmt.lib libvcruntime.lib libucrt.lib libcpmt.lib kernel32.lib advapi32.lib user32.lib

# Every function the game binds (NgxLibrary) must be exported.
exports=$(llvm-objdump -p "$work/nvsdk_ngx.dll" | sed -n '/^Export Table:/,/^$/p')
for symbol in Init_with_ProjectID Shutdown1 GetCapabilityParameters DestroyParameters CreateFeature1 \
    EvaluateFeature_C ReleaseFeature GetFeatureRequirements GetFeatureDeviceExtensionRequirements; do
    grep -qw "NVSDK_NGX_VULKAN_$symbol" <<<"$exports" || { echo "nvsdk_ngx.dll lacks NVSDK_NGX_VULKAN_$symbol" >&2; exit 1; }
done
for symbol in SetI SetUI SetF SetULL SetVoidPointer GetI GetUI GetF GetVoidPointer; do
    grep -qw "NVSDK_NGX_Parameter_$symbol" <<<"$exports" || { echo "nvsdk_ngx.dll lacks NVSDK_NGX_Parameter_$symbol" >&2; exit 1; }
done

mkdir -p "$out"
install -m644 "$work/nvsdk_ngx.dll" "$work/nvngx_dlss.dll" "$work/nvngx_dlssg.dll" "$out/"
install -m644 "$work/LICENSE.txt" "$out/NVIDIA-DLSS-LICENSE.txt"
echo "Copy nvsdk_ngx.dll, nvngx_dlss.dll and nvngx_dlssg.dll from $out into the game's sunflower/natives folder."

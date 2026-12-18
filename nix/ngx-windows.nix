# NVIDIA NGX for Windows from the DLSS SDK 310.9.16, linked on Linux: what ngx.nix is for Linux. NVIDIA ships the NGX
# entry points only as a static library, so lld-link turns it, unchanged, into nvsdk_ngx.dll, which exports them, and
# NVIDIA's DLSS DLLs go next to it, where the game tells NGX to look.
#
# The library with the static C runtime (nvsdk_ngx_s.lib) is used, so the DLL imports only kernel32, advapi32 and
# user32 and needs no Visual C++ redistributable. That runtime and the import libraries are Microsoft's, which nixpkgs
# fetches with xwin (windows.sdk) once its licence is accepted, as natives.nix does.
#
# NVIDIA's DLSS licence is not free: the SDK may only be passed on inside an application, never on its own.
{ lib
, stdenvNoCC
, fetchurl
, lld
, llvm
, windows
}:

let
  version = "310.9.16";

  sdkFile = path: hash: fetchurl {
    url = "https://raw.githubusercontent.com/NVIDIA/DLSS/v${version}/${path}";
    inherit hash;
  };

  entryPoints = sdkFile "lib/Windows_x86_64/x64/nvsdk_ngx_s.lib" "sha256-e5pSOcEUWvX2RatHKqBm+ep52zasgZViMSquadZfN2U=";
  # The release builds; the SDK's dev builds draw an on-screen indicator and take debug hotkeys.
  superResolution = sdkFile "lib/Windows_x86_64/rel/nvngx_dlss.dll" "sha256-0AtbCrKcPKEBtww6Xss6AbfvM3ZqM4OiihhiMIPmEj4=";
  frameGeneration = sdkFile "lib/Windows_x86_64/rel/nvngx_dlssg.dll" "sha256-jVnUmzZBDda2L+8lA6WHHTR0Fb2F2UP6CEhWOpXdUMc=";
  licence = sdkFile "LICENSE.txt" "sha256-1CFuOevvX5tQpnEuuze+61N5hipnczqZmcZR8hWSqvA=";

  microsoft = "${windows.sdk}";
in
stdenvNoCC.mkDerivation {
  pname = "nvidia-ngx-windows";
  inherit version;

  dontUnpack = true;
  # NVIDIA's binaries stay as shipped.
  dontFixup = true;

  nativeBuildInputs = [ lld llvm ];

  # NVIDIA marks not all of its functions for export, so a .def names them: every NVSDK_NGX_* function that the
  # library itself defines, read from it rather than listed here, but for those of Direct3D and CUDA, which are not
  # for Vulkan and would need their import libraries.
  buildPhase = ''
    runHook preBuild

    {
      echo "LIBRARY nvsdk_ngx"
      echo "EXPORTS"
      llvm-nm --defined-only ${entryPoints} 2>/dev/null \
        | awk '$2 == "T" && $3 ~ /^NVSDK_NGX_/ && $3 !~ /_(D3D11|D3D12|CUDA)_|D3d1[12]Resource$/ { print "    " $3 }' \
        | sort -u
    } > ngx.def

    lld-link /dll /machine:x64 /def:ngx.def /out:nvsdk_ngx.dll \
      /libpath:${microsoft}/crt/lib/x64 /libpath:${microsoft}/sdk/lib/um/x64 /libpath:${microsoft}/sdk/lib/ucrt/x64 \
      ${entryPoints} libcmt.lib libvcruntime.lib libucrt.lib libcpmt.lib kernel32.lib advapi32.lib user32.lib

    runHook postBuild
  '';

  installPhase = ''
    runHook preInstall

    install -Dm644 nvsdk_ngx.dll "$out/lib/nvsdk_ngx.dll"
    install -Dm644 ${superResolution} "$out/lib/nvngx_dlss.dll"
    install -Dm644 ${frameGeneration} "$out/lib/nvngx_dlssg.dll"
    install -Dm644 ${licence} "$out/share/licenses/nvidia-ngx/LICENSE.txt"

    runHook postInstall
  '';

  meta = {
    description = "NVIDIA NGX entry points and DLSS feature libraries for Vulkan on Windows";
    homepage = "https://github.com/NVIDIA/DLSS";
    license = lib.licenses.unfree;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    platforms = [ "x86_64-linux" ];
  };
}

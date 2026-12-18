# NVIDIA NGX for Linux from the DLSS SDK 310.9.16, which the game loads through java.lang.foreign for DLSS upscaling
# and frame generation. NVIDIA ships the NGX entry points only as a static library, so this links it, unchanged and
# with the linker alone, into a shared one. NVIDIA's feature libraries go next to it, where the game tells NGX to look.
#
# The library still needs the NGX core of the NVIDIA driver, libnvidia-ngx.so.1, which it finds with dlopen. On NixOS
# that lives in /run/opengl-driver/lib, which this shell doesn't put on LD_LIBRARY_PATH (see docs/limitations.md).
#
# NVIDIA's DLSS licence is not free: the SDK may only be passed on inside an application, never on its own.
{ lib
, stdenv
, fetchurl
}:

let
  version = "310.9.16";

  sdkFile = path: hash: fetchurl {
    url = "https://raw.githubusercontent.com/NVIDIA/DLSS/v${version}/${path}";
    inherit hash;
  };

  entryPoints = sdkFile "lib/Linux_x86_64/libnvsdk_ngx.a" "sha256-08ULsNliT8NeUCqOkpuPweK1BQF+vbhMDVtifhGiNd8=";
  # The release builds; the SDK's dev builds draw an on-screen indicator and take debug hotkeys.
  superResolution = sdkFile "lib/Linux_x86_64/rel/libnvidia-ngx-dlss.so.${version}"
    "sha256-MJgsk3r+2FyWuNMTMj3pplCi7sbeG7D3FLIXUPTOmPY=";
  frameGeneration = sdkFile "lib/Linux_x86_64/rel/libnvidia-ngx-dlssg.so.${version}"
    "sha256-V0g5yuAcg13k1YRcNsqc91Nh+BYL1SOXFCw2ok4p5vc=";
  licence = sdkFile "LICENSE.txt" "sha256-1CFuOevvX5tQpnEuuze+61N5hipnczqZmcZR8hWSqvA=";
in
stdenv.mkDerivation {
  pname = "nvidia-ngx";
  inherit version;

  dontUnpack = true;
  # NVIDIA's binaries stay as shipped.
  dontStrip = true;

  # Every object of the archive, so the shared library exports all NVSDK_NGX_* functions, not only the ones some
  # program of ours would have referenced.
  buildPhase = ''
    runHook preBuild

    $CXX -shared -o libnvsdk_ngx.so -Wl,-soname,libnvsdk_ngx.so \
      -Wl,--whole-archive ${entryPoints} -Wl,--no-whole-archive -ldl -lpthread

    runHook postBuild
  '';

  # NGX looks the feature libraries up by these exact versioned names.
  installPhase = ''
    runHook preInstall

    install -Dm755 libnvsdk_ngx.so "$out/lib/libnvsdk_ngx.so"
    install -Dm755 ${superResolution} "$out/lib/libnvidia-ngx-dlss.so.${version}"
    install -Dm755 ${frameGeneration} "$out/lib/libnvidia-ngx-dlssg.so.${version}"
    install -Dm644 ${licence} "$out/share/licenses/nvidia-ngx/LICENSE.txt"

    runHook postInstall
  '';

  doInstallCheck = true;
  installCheckPhase = ''
    for symbol in NVSDK_NGX_VULKAN_Init_with_ProjectID NVSDK_NGX_VULKAN_CreateFeature1 NVSDK_NGX_Parameter_SetI; do
      $NM -D --defined-only "$out/lib/libnvsdk_ngx.so" | grep -qw "$symbol" || { echo "missing $symbol"; exit 1; }
    done
  '';

  meta = {
    description = "NVIDIA NGX entry points and DLSS feature libraries for Vulkan on Linux";
    homepage = "https://github.com/NVIDIA/DLSS";
    license = lib.licenses.unfree;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    platforms = [ "x86_64-linux" ];
  };
}

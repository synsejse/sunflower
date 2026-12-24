# NVIDIA NGX for Linux from the DLSS SDK 310.9.16, which the game loads through java.lang.foreign for DLSS upscaling,
# Ray Reconstruction and frame generation. NVIDIA ships the NGX entry points only as a static library, so this links it,
# unchanged and with the linker alone, into a shared one. NVIDIA's feature libraries go next to it, where the game tells
# NGX to look.
#
# The library still needs the NGX core of the NVIDIA driver, libnvidia-ngx.so.1, which it finds with dlopen. On NixOS
# that lives in /run/opengl-driver/lib, which this shell doesn't put on LD_LIBRARY_PATH (see docs/limitations.md).
#
# NVIDIA's DLSS licence is not free: the SDK may only be passed on inside an application, never on its own.
{ lib
, stdenv
, callPackage
, gcc-unwrapped
}:

let
  sdk = callPackage ../dlss-sdk.nix { };
  inherit (sdk) version;

  entryPoints = sdk.file "lib/Linux_x86_64/libnvsdk_ngx.a" "sha256-08ULsNliT8NeUCqOkpuPweK1BQF+vbhMDVtifhGiNd8=";
  # The release builds; the SDK's dev builds draw an on-screen indicator and take debug hotkeys.
  superResolution = sdk.file "lib/Linux_x86_64/rel/libnvidia-ngx-dlss.so.${version}"
    "sha256-MJgsk3r+2FyWuNMTMj3pplCi7sbeG7D3FLIXUPTOmPY=";
  rayReconstruction = sdk.file "lib/Linux_x86_64/rel/libnvidia-ngx-dlssd.so.${version}"
    "sha256-pdWd4YhB8Vd5A53aVnoV3XI7pzeRX0iScf218Qn7+5Y=";
  frameGeneration = sdk.file "lib/Linux_x86_64/rel/libnvidia-ngx-dlssg.so.${version}"
    "sha256-V0g5yuAcg13k1YRcNsqc91Nh+BYL1SOXFCw2ok4p5vc=";
in
stdenv.mkDerivation {
  pname = "nvidia-ngx";
  inherit version;

  dontUnpack = true;
  # NVIDIA's binaries stay as shipped.
  dontStrip = true;

  # Every object of the archive, so the shared library exports all NVSDK_NGX_* functions, not only the ones some
  # program of ours would have referenced. NVIDIA compiled them with GCC, so they need its C++ library.
  buildPhase = ''
    runHook preBuild

    $CC -shared -o libnvsdk_ngx.so -Wl,-soname,libnvsdk_ngx.so \
      -Wl,--whole-archive ${entryPoints} -Wl,--no-whole-archive \
      -Wl,--allow-shlib-undefined ${lib.getLib gcc-unwrapped}/lib/libstdc++.so.6 -ldl -lpthread

    runHook postBuild
  '';

  # NGX looks the feature libraries up by these exact versioned names.
  installPhase = ''
    runHook preInstall

    install -Dm755 libnvsdk_ngx.so "$out/lib/libnvsdk_ngx.so"
    install -Dm755 ${superResolution} "$out/lib/libnvidia-ngx-dlss.so.${version}"
    install -Dm755 ${rayReconstruction} "$out/lib/libnvidia-ngx-dlssd.so.${version}"
    install -Dm755 ${frameGeneration} "$out/lib/libnvidia-ngx-dlssg.so.${version}"
    install -Dm644 ${sdk.licence} "$out/share/licenses/nvidia-ngx/LICENSE.txt"

    runHook postInstall
  '';

  meta = {
    description = "NVIDIA NGX entry points and DLSS feature libraries for Vulkan on Linux";
    homepage = "https://github.com/NVIDIA/DLSS";
    license = lib.licenses.unfree;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    platforms = [ "x86_64-linux" ];
  };
}

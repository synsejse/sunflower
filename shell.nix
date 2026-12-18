# Dev shell (`nix-shell`, or `nix develop` via flake.nix).
# Common commands: `./gradlew genSources`, `./gradlew runClient`.
{ pkgs ? import <nixpkgs> { } }:

let
  jdk = pkgs.jdk25;

  # The denoiser, only packaged for x86-64. Without it the game still runs, with noisy light.
  nrd = if pkgs.stdenv.hostPlatform.isx86_64 then pkgs.callPackage ./nix/nrd.nix { } else null;

  # The FSR 4 upscaler, an experiment: Linux on x86-64 only. Without it the game renders every pixel itself.
  fsr4up = if pkgs.stdenv.hostPlatform.isx86_64 && pkgs.stdenv.hostPlatform.isLinux
    then pkgs.callPackage ./nix/fsr4up.nix { }
    else null;

  # FSR 4 frame generation, an experiment under the same conditions. Without it every frame shown is a traced one.
  fsr4fg = if pkgs.stdenv.hostPlatform.isx86_64 && pkgs.stdenv.hostPlatform.isLinux
    then pkgs.callPackage ./nix/fsr4fg.nix { }
    else null;

  # FSR 3.1 upscaling and frame generation in one library, built from AMD's source, under the same conditions.
  fsr3 = if pkgs.stdenv.hostPlatform.isx86_64 && pkgs.stdenv.hostPlatform.isLinux
    then pkgs.callPackage ./nix/fsr3.nix { }
    else null;

  # NVIDIA NGX for DLSS, an experiment under the same conditions. Its licence is unfree, so only this package is let
  # through. Without it there is no DLSS.
  ngx = if pkgs.stdenv.hostPlatform.isx86_64 && pkgs.stdenv.hostPlatform.isLinux
    then (import pkgs.path {
      inherit (pkgs.stdenv.hostPlatform) system;
      config.allowUnfreePredicate = drv: pkgs.lib.getName drv == "nvidia-ngx";
    }).callPackage ./nix/ngx.nix { }
    else null;

  # System loader, windowing and audio libs dlopen()ed by Minecraft's bundled LWJGL natives.
  runtimeLibs = with pkgs; [
    vulkan-loader
    libGL
    glfw
    openal
    libpulseaudio
    alsa-lib
    flite
    udev
    stdenv.cc.cc.lib

    wayland
    libxkbcommon
    libx11
    libxcursor
    libxext
    libxrandr
    libxxf86vm
    libxi
  ];
in
pkgs.mkShell {
  name = "sunflower";

  packages = with pkgs; [
    jdk
    shader-slang                # slangc
    spirv-tools                 # spirv-val, spirv-opt, spirv-dis
    vulkan-tools                # vulkaninfo, vkcube
    vulkan-validation-layers    # VK_LAYER_KHRONOS_validation
    gamescope                   # headless compositor
    mangohud                    # Vulkan HUD overlay
  ] ++ runtimeLibs;

  JAVA_HOME = jdk.home;
  LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath runtimeLibs;
  VK_LAYER_PATH = "${pkgs.vulkan-validation-layers}/share/vulkan/explicit_layer.d";
  # build.gradle hands it to the game.
  SUNFLOWER_NRD_LIB = if nrd != null then "${nrd}/lib/libNRD.so" else null;
  SUNFLOWER_FSR4_LIB = if fsr4up != null then "${fsr4up}/lib/amd_fidelityfx_upscaler_vk.so" else null;
  SUNFLOWER_FSR4_FG_LIB = if fsr4fg != null then "${fsr4fg}/lib/amd_fidelityfx_framegeneration_vk.so" else null;
  SUNFLOWER_FSR3_LIB = if fsr3 != null then "${fsr3}/lib/amd_fidelityfx_vk.so" else null;
  # NGX loads the DLSS feature libraries from the same folder.
  SUNFLOWER_NGX_LIB = if ngx != null then "${ngx}/lib/libnvsdk_ngx.so" else null;
  # gamescope's WSI layer, which offers HDR10 swapchains under it; scripts/headless.sh loads it with RT_HDR=1.
  RT_GAMESCOPE_WSI = "${pkgs.gamescope-wsi}/share/vulkan/implicit_layer.d";
  # MangoHud's Vulkan implicit layer (remains inactive until -Prt.mangoHud or MANGOHUD=1).
  RT_MANGOHUD_LAYER = "${pkgs.mangohud}/share/vulkan/implicit_layer.d";

  shellHook = ''
    # Make Gradle use this JDK, not whatever the toolchain resolver finds.
    export ORG_GRADLE_JAVA_INSTALLATIONS_PATHS="$JAVA_HOME"
    export GRADLE_OPTS="-Dorg.gradle.java.installations.auto-download=false"
    # Expose MangoHud's implicit layer to the Vulkan loader (remains inactive until MANGOHUD=1).
    case ":''${VK_ADD_IMPLICIT_LAYER_PATH:-}:" in
      *":$RT_MANGOHUD_LAYER:"*) ;;
      *) export VK_ADD_IMPLICIT_LAYER_PATH="$RT_MANGOHUD_LAYER''${VK_ADD_IMPLICIT_LAYER_PATH:+:$VK_ADD_IMPLICIT_LAYER_PATH}" ;;
    esac
  '';
}

# Dev shell (`nix-shell`, or `nix develop` via flake.nix).
# Common commands: `./gradlew genSources`, `./gradlew runClient`.
{ pkgs ? import <nixpkgs> { } }:

let
  jdk = pkgs.jdk25;

  # The vendors' libraries that the game calls: NRD for denoising, and FSR and NVIDIA's NGX for upscaling
  # and frame generation. Only for Linux on x86-64; without them the game still runs, with noisy light.
  natives = if pkgs.stdenv.hostPlatform.isx86_64 && pkgs.stdenv.hostPlatform.isLinux
    then (import ./nix/natives.nix { inherit pkgs; }).linux
    else null;

  # NVIDIA's shader headers, which slangc needs to compile ours.
  rtxShaders = pkgs.callPackage ./nix/rtx-shaders.nix { };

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
  # NVIDIA's NGX looks for the driver's libnvidia-ngx.so.1 there on NixOS. The folder doesn't exist elsewhere.
  LD_LIBRARY_PATH = "${pkgs.lib.makeLibraryPath runtimeLibs}:/run/opengl-driver/lib";
  VK_LAYER_PATH = "${pkgs.vulkan-validation-layers}/share/vulkan/explicit_layer.d";
  # build.gradle hands it to the game.
  SUNFLOWER_NATIVES = natives;
  # The jars get libraries from the same packages as this shell, also under flake.nix.
  NIX_PATH = "nixpkgs=${toString pkgs.path}";
  # build.gradle hands it to slangc.
  SUNFLOWER_RTX_SHADERS = rtxShaders;
  # gamescope's WSI layer, which offers HDR10 swapchains under it; scripts/headless.sh loads it with RT_HDR=1.
  RT_GAMESCOPE_WSI = "${pkgs.gamescope-wsi}/share/vulkan/implicit_layer.d";
  # Mesa's software driver, which scripts/headless.sh has the game render with if RT_SOFTWARE=1.
  RT_SOFTWARE_DRIVER = "${pkgs.mesa}/share/vulkan/icd.d/lvp_icd.x86_64.json";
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

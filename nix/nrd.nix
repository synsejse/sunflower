# NVIDIA Real-time Denoisers as a shared library with embedded SPIR-V, which the game loads through java.lang.foreign.
# NrdLibrary checks the version, both encodings and the register spaces at startup, so change them together.
#
# For Windows it is cross-compiled with MinGW (`pkgsCross.mingwW64`, see nix/windows-natives.nix): NRD's interface is
# plain C, so the DLL doesn't have to come from Microsoft's compiler.
#
# Distributed under the NVIDIA RTX SDKs license (installed next to the library). `meta.license` doesn't declare it,
# because nixpkgs refuses to evaluate an unfree package without the user's `allowUnfree`.
{ lib
, stdenv
, fetchFromGitHub
, buildPackages
, cmake
, ninja
, windows
}:

let
  # The revisions that NRD's CMakeLists.txt would download by itself.
  shaderMake = fetchFromGitHub {
    owner = "NVIDIA-RTX";
    repo = "ShaderMake";
    rev = "3f01623a76b092ac127d2debd79a672f55d77665";
    hash = "sha256-SjnjqFFoSuIOZKYNVEaDs6QzfHRE7zpOgKleEwUMJ0s=";
  };
  mathLib = fetchFromGitHub {
    owner = "NVIDIA-RTX";
    repo = "MathLib";
    tag = "v11";
    hash = "sha256-SDXZYaR7CfAPnYaYrh5d+QIav6OCcljwPNMyuquMbSM=";
  };

  # Runs at build time, on the machine that builds.
  dxc = lib.getExe' buildPackages.directx-shader-compiler "dxc";

  isWindows = stdenv.hostPlatform.isWindows;

  # NRD builds ShaderMake with its own compiler and then runs it, which a cross-compiler's output can't be.
  shaderMakeTool = buildPackages.stdenv.mkDerivation {
    pname = "shadermake";
    version = "0-unstable-${lib.substring 0 7 shaderMake.rev}";
    src = shaderMake;
    sourceRoot = "${shaderMake.name}/ShaderMake";
    nativeBuildInputs = [ buildPackages.cmake buildPackages.ninja ];
    installPhase = ''
      runHook preInstall
      install -Dm755 ShaderMake "$out/bin/ShaderMake"
      runHook postInstall
    '';
  };
in
stdenv.mkDerivation {
  pname = "nrd";
  version = "4.18.0";

  src = fetchFromGitHub {
    owner = "NVIDIA-RTX";
    repo = "NRD";
    rev = "8f12a22fc90e6a3c7f5da4c9c3103633c842963a"; # v4.18.0
    hash = "sha256-x2Gzdbx38mX0lF2lx1IV+l/qo2nFAd9t57dX680vADE=";
  };

  # Without material IDs in the normal encoding, CompareMaterials is a scalar. HLSL casts that to a vector, but doesn't
  # accept it as the only argument of a vector's constructor.
  #
  # With everything in one register space, one set of push descriptors holds all that a dispatch binds.
  postPatch = ''
    for denoiser in REBLUR RELAX; do
      substituteInPlace "Shaders/''${denoiser}_TemporalAccumulation.cs.hlsl" \
        --replace-fail "float3( CompareMaterials(" "(float3)( CompareMaterials(" \
        --replace-fail "float4( CompareMaterials(" "(float4)( CompareMaterials("
    done
    sed -i -E 's/^(#define NRD_CONSTANT_BUFFER_AND_SAMPLERS_SPACE_INDEX +)1/\10/' Shaders/NRD.hlsli
    grep -qE '^#define NRD_CONSTANT_BUFFER_AND_SAMPLERS_SPACE_INDEX +0' Shaders/NRD.hlsli
  '' + lib.optionalString isWindows ''
    substituteInPlace CMakeLists.txt --replace-fail \
      "# ShaderMake general arguments" \
      'set(SHADERMAKE_PATH "${shaderMakeTool}/bin/ShaderMake")'
    # Written on a file system that doesn't tell upper case from lower.
    substituteInPlace Resources/NRD.rc --replace-fail '"version.h"' '"Version.h"'
  '';

  nativeBuildInputs = [ cmake ninja ];
  # The copy of ShaderMake that NRD still builds, though it isn't run, wants pthreads.
  buildInputs = lib.optionals isWindows [ windows.pthreads ];

  cmakeFlags = [
    (lib.cmakeFeature "CMAKE_BUILD_TYPE" "Release")

    (lib.cmakeBool "FETCHCONTENT_FULLY_DISCONNECTED" true)
    (lib.cmakeFeature "FETCHCONTENT_SOURCE_DIR_SHADERMAKE" "${shaderMake}")
    (lib.cmakeFeature "FETCHCONTENT_SOURCE_DIR_MATHLIB" "${mathLib}")
    # ShaderMake would otherwise download a compiler.
    (lib.cmakeBool "SHADERMAKE_FIND_COMPILERS" false)
    (lib.cmakeFeature "SHADERMAKE_DXC_PATH" dxc)
    (lib.cmakeFeature "SHADERMAKE_DXC_VK_PATH" dxc)

    (lib.cmakeBool "NRD_STATIC_LIBRARY" false)
    (lib.cmakeBool "NRD_NRI" false)
    (lib.cmakeBool "NRD_EMBEDS_SPIRV_SHADERS" true)
    (lib.cmakeBool "NRD_EMBEDS_DXIL_SHADERS" false)
    (lib.cmakeBool "NRD_EMBEDS_DXBC_SHADERS" false)
    # Quad intrinsics need VK_KHR_compute_shader_derivatives, which isn't part of Vulkan 1.4.
    (lib.cmakeBool "NRD_SUPPORTS_QUAD_INTRINSICS" false)
    # Inputs that Sunflower has none of would cost time in every pixel.
    (lib.cmakeBool "NRD_SUPPORTS_VIEWPORT_OFFSET" false)
    (lib.cmakeBool "NRD_SUPPORTS_CHECKERBOARD" false)
    (lib.cmakeBool "NRD_SUPPORTS_DISOCCLUSION_THRESHOLD_MIX" false)
    # Where the light has changed, see light_change_pass.slang.
    (lib.cmakeBool "NRD_SUPPORTS_HISTORY_CONFIDENCE" true)
    # nrd::NormalEncoding::RGBA16_SNORM, which also reads plain normals from a float image.
    (lib.cmakeFeature "NRD_NORMAL_ENCODING" "4")
    # nrd::RoughnessEncoding::LINEAR
    (lib.cmakeFeature "NRD_ROUGHNESS_ENCODING" "1")
  ] ++ lib.optionals isWindows [
    # NRD's maths takes the abs of a float for the overloaded one, which MinGW's <cstdlib> only declares in std.
    (lib.cmakeFeature "CMAKE_CXX_FLAGS" "-includestdlib.h")
    # One file that needs nothing of MinGW beside it.
    (lib.cmakeFeature "CMAKE_SHARED_LINKER_FLAGS" "-static")
  ];

  # NRD has no install target and links into its source directory.
  installPhase = ''
    runHook preInstall

    ${if isWindows
      # Under the name that NRD has on Windows, where libraries have no prefix.
      then ''install -Dm755 ../_Bin/libNRD.dll "$out/lib/NRD.dll"''
      else ''install -Dm755 ../_Bin/libNRD.so "$out/lib/libNRD.so"''}
    install -Dm644 -t "$out/include" ../Include/*.h
    install -Dm644 ../LICENSE.txt "$out/share/licenses/nrd/LICENSE.txt"

    runHook postInstall
  '';

  meta = {
    description = "Spatio-temporal denoisers for ray-traced signals";
    homepage = "https://github.com/NVIDIA-RTX/NRD";
    platforms = [ "x86_64-linux" "x86_64-windows" ];
  };
}

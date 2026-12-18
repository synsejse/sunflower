# AMD FSR Frame Generation 4.0.2 for Linux, which the game loads through java.lang.foreign. AMD ships it for Vulkan only
# as a Windows DLL. fsr4fg-vk is an independent library that answers the same FSR API calls with AMD's own shaders and
# network data, which its build reads out of that DLL. Neither is AMD's library, and AMD doesn't support it.
#
# Both are under the MIT license; the notices are installed next to the library, which carries AMD's data.
{ lib
, stdenv
, fetchFromGitHub
, fetchurl
, cmake
, ninja
, python3
, spirv-headers
, spirv-tools
, vulkan-headers
}:

let
  # The DLL that the library's data/model.json describes. Only read, never run.
  amdFrameGeneration = fetchurl {
    url = "https://raw.githubusercontent.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/v2.4.0/Kits/FidelityFX/signedbin/amd_fidelityfx_framegeneration_vk.dll";
    hash = "sha256-0ALav/jF5x6qcV/JlDjNTcgSMCYqeJexa8QC7+w0mLQ=";
  };
in
stdenv.mkDerivation {
  pname = "fsr4fg-vk";
  version = "4.0.2-unstable-2026-11-16";

  src = fetchFromGitHub {
    owner = "auz466";
    repo = "fsr4fg-vk";
    rev = "d61d9bb748bf7c9bcbe4cd8ddee15f11a9ba8ddc";
    hash = "sha256-vfGclAmUzbgPdqL2hkk1nBKbKrvzmYFsEz/M2ljEry0=";
  };

  # The build rewrites some of AMD's shaders, which takes the SPIR-V grammar, and checks them with spirv-val.
  nativeBuildInputs = [ cmake ninja python3 spirv-tools ];
  buildInputs = [ vulkan-headers ];
  env.SPIRV_HEADERS_DIR = "${spirv-headers}";

  cmakeFlags = [
    (lib.cmakeFeature "CMAKE_BUILD_TYPE" "Release")
    (lib.cmakeFeature "FSR4FG_AMD_DLL" "${amdFrameGeneration}")
    # Both only compare the library with AMD's DLL under Wine.
    (lib.cmakeBool "FSR4FG_BUILD_HARNESS" false)
    (lib.cmakeBool "FSR4FG_BUILD_HARNESS_EXE" false)
  ];

  # There is no install target.
  installPhase = ''
    runHook preInstall

    install -Dm755 amd_fidelityfx_framegeneration_vk.so "$out/lib/amd_fidelityfx_framegeneration_vk.so"
    install -Dm644 -t "$out/share/licenses/fsr4fg-vk" ../LICENSE ../THIRD_PARTY_NOTICES.md

    runHook postInstall
  '';

  # AMD's own library, which the game uses as it is on Windows (nix/windows-natives.nix).
  passthru.amdLibrary = amdFrameGeneration;

  meta = {
    description = "Native Linux Vulkan implementation of AMD FSR Frame Generation 4.0.2";
    homepage = "https://github.com/auz466/fsr4fg-vk";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

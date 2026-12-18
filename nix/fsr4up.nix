# AMD FSR 4.1.2 upscaling for Linux, which the game loads through java.lang.foreign. AMD ships it for Vulkan only as a
# Windows DLL. fsr4up-vk is an independent library that answers the same FSR API calls with AMD's own shaders and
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
, vulkan-headers
}:

let
  # The DLL that the library's data/model.json describes. Only read, never run.
  amdUpscaler = fetchurl {
    url = "https://raw.githubusercontent.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/v2.4.0/Kits/FidelityFX/signedbin/amd_fidelityfx_upscaler_vk.dll";
    hash = "sha256-Sn6JWvbgthXUCoTVnrjCsQVK2RzdDHOVZ5QCcNUb2rc=";
  };
in
stdenv.mkDerivation {
  pname = "fsr4up-vk";
  version = "4.1.2-unstable-2026-11-16";

  src = fetchFromGitHub {
    owner = "auz466";
    repo = "fsr4up-vk";
    rev = "bef010431d775de1d07e1145d387798ecf84c47b";
    hash = "sha256-nBBOgRKjSzyIpW2F6Sn9/X+orTfZCtyJYNczKsGwFqU=";
  };

  nativeBuildInputs = [ cmake ninja python3 ];
  buildInputs = [ vulkan-headers ];

  cmakeFlags = [
    (lib.cmakeFeature "CMAKE_BUILD_TYPE" "Release")
    (lib.cmakeFeature "FSR4UP_AMD_DLL" "${amdUpscaler}")
    # Both only compare the library with AMD's DLL under Wine.
    (lib.cmakeBool "FSR4UP_BUILD_HARNESS" false)
    (lib.cmakeBool "FSR4UP_BUILD_HARNESS_EXE" false)
  ];

  # There is no install target.
  installPhase = ''
    runHook preInstall

    install -Dm755 amd_fidelityfx_upscaler_vk.so "$out/lib/amd_fidelityfx_upscaler_vk.so"
    install -Dm644 -t "$out/share/licenses/fsr4up-vk" ../LICENSE ../THIRD_PARTY_NOTICES.md

    runHook postInstall
  '';

  # AMD's own library, which the game uses as it is on Windows (nix/windows-natives.nix).
  passthru.amdLibrary = amdUpscaler;

  meta = {
    description = "Native Linux Vulkan implementation of AMD FSR 4.1.2 upscaling";
    homepage = "https://github.com/auz466/fsr4up-vk";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

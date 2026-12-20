# AMD FSR 4.1.2 upscaling for Linux, which the game loads through java.lang.foreign. AMD ships it for Vulkan only as a
# Windows DLL. fsr4up-vk is an independent library that answers the same FSR API calls with AMD's own shaders and
# network data, which its build reads out of that DLL. Neither is AMD's library, and AMD doesn't support it.
#
# Both are under the MIT license; the notices are installed next to the library, which carries AMD's data.
{ lib
, stdenv
, callPackage
, fetchFromGitHub
, cmake
, ninja
, python3
, spirv-tools
, vulkan-headers
}:

let
  # The DLL that the library's data/model.json describes. Only read, never run.
  amdUpscaler = (callPackage ../windows/fsr.nix { }).upscaler;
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

  nativeBuildInputs = [ cmake ninja python3 spirv-tools ];
  buildInputs = [ vulkan-headers ];

  postPatch = ''
    cp ${./fsr4_spirv.py} tools/fsr4_spirv.py
    sed -i '/^sys.path.insert/a from fsr4_spirv import made_valid' tools/setup.py
    substituteInPlace tools/setup.py \
      --replace-fail 'blob = by_sha[sha]' 'blob = made_valid(by_sha[sha], upscaler=True)'
  '';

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

  meta = {
    description = "Native Linux Vulkan implementation of AMD FSR 4.1.2 upscaling";
    homepage = "https://github.com/auz466/fsr4up-vk";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

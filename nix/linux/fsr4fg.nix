# AMD FSR Frame Generation 4.0.2 for Linux, which the game loads through java.lang.foreign. AMD ships it for Vulkan only
# as a Windows DLL. fsr4fg-vk is an independent library that answers the same FSR API calls with AMD's own shaders and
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
, spirv-headers
, spirv-tools
, vulkan-headers
}:

let
  # The DLL that the library's data/model.json describes. Only read, never run.
  amdFrameGeneration = (callPackage ../windows/fsr.nix { }).frameGeneration;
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

  postPatch = ''
    # A pass that clears the border of a tensor shares the barrier of the pass before it, though both may write the
    # same words of the scratch buffer. Both write zeros there, but Vulkan wants a barrier between any two writes.
    # That costs 0.15 ms on top of the 1.94 ms that a picture takes at 2560x1440 on an RX 9060 XT.
    substituteInPlace src/fsr4fg.cpp \
      --replace-fail 'const uint32_t joined = border_joins(*c);' 'const uint32_t joined = 0;'

    cp ${./fsr4_spirv.py} tools/fsr4_spirv.py
    sed -i '/^sys.path.insert/a from fsr4_spirv import made_valid' tools/setup.py
    substituteInPlace tools/setup.py \
      --replace-fail 'fixed = spv_fix.for_port(blob)' 'fixed = made_valid(spv_fix.for_port(blob))'
  '';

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

  meta = {
    description = "Native Linux Vulkan implementation of AMD FSR Frame Generation 4.0.2";
    homepage = "https://github.com/auz466/fsr4fg-vk";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

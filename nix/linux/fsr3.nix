# AMD FSR 3.1 upscaling for Linux, which the game loads through java.lang.foreign. AMD ships the Vulkan upscaler
# only as a Windows DLL. This builds FSR 3.1.4 from the FidelityFX SDK 1.1.4, the last release with a Vulkan backend.
# AMD doesn't support this build.
#
# AMD's CMake files only drive Visual Studio, so fsr3/CMakeLists.txt replaces them. fsr3/linux.patch selects just the
# upscaler and makes the shader compiler and Vulkan backend build with GCC. The shaders are AMD's GLSL, compiled by
# glslang. The patch also fixes four AMD bugs that Windows hides. Scratch arrays packed at 4 bytes fault on aligned
# stores. The backend looks up vkGetBufferMemoryRequirements2 by its KHR name and leaves storage buffers out
# of its descriptor pool. GLSL declares the RGBA16F luma history as rgba8.
# FfxDevice defers destruction of image views on both systems.
#
# The SDK is under the MIT license; its notice is installed next to the library.
{ lib
, stdenv
, fetchFromGitHub
, cmake
, ninja
, glibc
, glslang
, vulkan-headers
, vulkan-loader
}:

stdenv.mkDerivation {
  pname = "fidelityfx-fsr3-vk";
  version = "1.1.4";

  src = fetchFromGitHub {
    owner = "GPUOpen-LibrariesAndSDKs";
    repo = "FidelityFX-SDK";
    rev = "c6efa6bf7f2027b3ec94f28578bb5965eabb9e55"; # v1.1.4
    hash = "sha256-SjuTG8gnNvnRQYmea7mzcaSBb+yxJde2EExm9r0EISQ=";
  };

  patches = [ ./fsr3/linux.patch ];

  postPatch = ''
    cp ${./fsr3/CMakeLists.txt} CMakeLists.txt
  '';

  nativeBuildInputs = [ cmake ninja glslang ];
  buildInputs = [ vulkan-headers vulkan-loader ];

  cmakeFlags = [
    (lib.cmakeFeature "CMAKE_BUILD_TYPE" "Release")
    # AMD's shader compiler runs during the build, where /lib64 has no dynamic linker.
    (lib.cmakeFeature "CMAKE_EXE_LINKER_FLAGS" "-Wl,--dynamic-linker=${glibc}/lib/ld-linux-x86-64.so.2")
  ];

  postInstall = ''
    install -Dm644 ../LICENSE.txt "$out/share/licenses/fidelityfx-fsr3-vk/LICENSE.txt"
  '';

  meta = {
    description = "AMD FSR 3.1 upscaling for Vulkan on Linux, built from the FidelityFX SDK 1.1.4";
    homepage = "https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

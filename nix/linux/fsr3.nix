# AMD FSR 3.1 upscaling and frame generation for Linux, which the game loads through java.lang.foreign. AMD ships FSR 3.1
# for Vulkan only as Windows DLLs. This builds AMD's own source of the FidelityFX SDK 1.1.4, the last release with a
# Vulkan backend, into one library that answers the same FSR API calls (ffx-api) with the FSR 3.1.4 upscaler and FSR 3.1
# frame generation (frame interpolation 1.1.3 and optical flow 1.1.2). It is not AMD's binary, and AMD doesn't support it.
#
# AMD's CMake files only drive Visual Studio, so fsr3/CMakeLists.txt replaces them, and fsr3/linux.patch makes the source
# build with GCC: the shader compiler's GLSL path, the Win32 bits of the backend, and no frame generation swapchain,
# which is Win32 code that the game doesn't need. The shaders are AMD's GLSL, compiled by glslang.
# It also fixes four AMD bugs that Windows hides: scratch arrays packed at 4 bytes (GCC's aligned stores fault), the
# KHR-only name of vkGetBufferMemoryRequirements2 (NULL on a device without that extension), a descriptor pool that
# leaves out its storage buffers, and luma history declared rgba8 in GLSL while the image is RGBA16F. A fifth is fixed
# below, where the backend's image views are freed too early.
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

  # The backend frees an effect's image views after it has recorded this many more times. Frame generation records twice
  # a frame, so with AMD's 4 the views of its first half go while the frame before may still be on the GPU
  # (VUID-vkDestroyImageView-imageView-01026). With 8 they outlive four frames, as the upscaler's already do.
  postPatch = ''
    cp ${./fsr3/CMakeLists.txt} CMakeLists.txt
    substituteInPlace sdk/include/FidelityFX/host/ffx_types.h \
      --replace-fail "#define FFX_MAX_QUEUED_FRAMES          (4)" "#define FFX_MAX_QUEUED_FRAMES          (8)"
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
    description = "AMD FSR 3.1 upscaling and frame generation for Vulkan on Linux, built from the FidelityFX SDK 1.1.4";
    homepage = "https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK";
    license = lib.licenses.mit;
    platforms = [ "x86_64-linux" ];
  };
}

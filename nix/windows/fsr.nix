# AMD's signed Vulkan upscaler for FSR 4 and FSR 3.1 from the FidelityFX SDK 2.4. The game loads it on Windows.
# linux/fsr4up.nix reads its shaders and network data for Linux. The SDK's MIT notice comes from linux/fsr3.nix.
{ fetchurl }:

fetchurl {
  url = "https://raw.githubusercontent.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/v2.4.0/Kits/FidelityFX/signedbin/amd_fidelityfx_upscaler_vk.dll";
  hash = "sha256-Sn6JWvbgthXUCoTVnrjCsQVK2RzdDHOVZ5QCcNUb2rc=";
}

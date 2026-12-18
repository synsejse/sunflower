# AMD's own FSR libraries for Vulkan, signed, from the FidelityFX SDK 2.4. Each holds FSR 4 and FSR 3.1, and the game
# loads them as they are on Windows. The libraries for Linux are made from them: linux/fsr4up.nix and linux/fsr4fg.nix
# read their shaders and network data.
#
# The SDK is under the MIT license (the notice that linux/fsr3.nix installs).
{ fetchurl }:

let
  signed = file: hash: fetchurl {
    url = "https://raw.githubusercontent.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/v2.4.0/Kits/FidelityFX/signedbin/${file}";
    inherit hash;
  };
in
{
  upscaler = signed "amd_fidelityfx_upscaler_vk.dll" "sha256-Sn6JWvbgthXUCoTVnrjCsQVK2RzdDHOVZ5QCcNUb2rc=";
  frameGeneration = signed "amd_fidelityfx_framegeneration_vk.dll"
    "sha256-0ALav/jF5x6qcV/JlDjNTcgSMCYqeJexa8QC7+w0mLQ=";
}

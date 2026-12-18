# The vendors' libraries for Windows on x86-64, under the file names that the game looks for in its folder
# sunflower/natives (NativeLibrary.java). Built on Linux:
#
#   nix-build nix/windows-natives.nix
#
# and the files of ./result go into <game folder>/sunflower/natives on the Windows machine.
{ pkgs ? import <nixpkgs> { } }:

let
  nrd = pkgs.pkgsCross.mingwW64.callPackage ./nrd.nix { };

  # AMD's signed libraries, which hold FSR 4 and FSR 3.1 each.
  amdUpscaler = (pkgs.callPackage ./fsr4up.nix { }).amdLibrary;
  amdFrameGeneration = (pkgs.callPackage ./fsr4fg.nix { }).amdLibrary;
in
pkgs.runCommand "sunflower-natives-windows" { } ''
  mkdir -p "$out"
  cp ${nrd}/lib/NRD.dll "$out/NRD.dll"
  cp ${amdUpscaler} "$out/amd_fidelityfx_upscaler_vk.dll"
  cp ${amdFrameGeneration} "$out/amd_fidelityfx_framegeneration_vk.dll"
  cp ${nrd}/share/licenses/nrd/LICENSE.txt "$out/NRD-LICENSE.txt"
''

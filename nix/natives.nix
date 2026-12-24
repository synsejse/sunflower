# The vendors' libraries for one system on x86-64 in one folder, under the file names that the game looks for
# (NativeLibrary.java), with their licences. shell.nix hands the game the folder for Linux, build.gradle packs a folder
# into the mod's jar for that system (linuxJar, windowsJar), and such a jar unpacks it on its first start
# (BundledNatives.java). By hand:
#
#   nix-build nix/natives.nix -A linux
#   nix-build nix/natives.nix -A windows
#
# What serves both systems is next to this file (nrd.nix, which is cross-compiled, and dlss-sdk.nix); what only one
# has is in linux/ and windows/.
#
# Both folders are built on Linux. Building them accepts NVIDIA's DLSS licence and, for Windows, Microsoft's for the C
# runtime that NVIDIA's library is linked with; neither lets the files be passed on by themselves.
{ pkgs ? import <nixpkgs> { } }:

let
  inherit (pkgs) lib;

  licensed = import pkgs.path {
    inherit (pkgs.stdenv.hostPlatform) system;
    config = {
      allowUnfreePredicate = drv:
        builtins.elem (lib.getName drv) [ "nvidia-ngx" "nvidia-ngx-windows" "win-sdk" "xwin-fetch-msvc" ];
      microsoftVisualStudioLicenseAccepted = true;
    };
  };

  # Compiles for older Linux systems too.
  portable = pkgs.callPackage ./linux/portable.nix { };

  # nrd.nix serves both systems; what only one has is in its folder.
  nrd = pkgs.callPackage ./nrd.nix { stdenv = portable; };
  nrdWindows = pkgs.pkgsCross.mingwW64.callPackage ./nrd.nix { };
  fsr4up = pkgs.callPackage ./linux/fsr4up.nix { stdenv = portable; };
  fsr4fg = pkgs.callPackage ./linux/fsr4fg.nix { stdenv = portable; };
  fsr3 = pkgs.callPackage ./linux/fsr3.nix { stdenv = portable; };
  fsrWindows = pkgs.callPackage ./windows/fsr.nix { };
  ngx = licensed.callPackage ./linux/ngx.nix { stdenv = licensed.callPackage ./linux/portable.nix { }; };
  ngxWindows = licensed.callPackage ./windows/ngx.nix { };

  # The Java packages that bind a vendor's library each. They name every function they look up.
  bindings = {
    nrd = ../src/client/java/com/synsenetwork/sunflower/client/nrd;
    fsr = ../src/client/java/com/synsenetwork/sunflower/client/fsr;
    dlss = ../src/client/java/com/synsenetwork/sunflower/client/dlss;
  };

  # `libraries` are files by name, each from a `source` and, if Java binds it, with its `bindings`. They are links, so
  # that a folder costs nothing to make again when the Java changes.
  folder = system: libraries: licences: pkgs.runCommand "sunflower-natives-${system}"
    {
      nativeBuildInputs = [ pkgs.llvm ];
    } ''
    # A library must export every function that the game looks up in it. The names are read from the Java, and the
    # exports from the file, so that neither a new binding nor a new build of a library fails on a player's machine.
    requireExports() {
      local exports bound
      case "$1" in
        *.dll) exports=$(llvm-objdump -p "$1" | sed -n '/^Export Table:/,/^$/p') ;;
        *) exports=$(llvm-nm -D --defined-only "$1") ;;
      esac

      bound=$(grep -rzohP '(findOrThrow\(|bind\(symbols,)\s*"\K\w+' "$2" | tr '\0' '\n' | sort -u)
      [ -n "$bound" ] || { echo "found no functions that $2 looks up"; exit 1; }
      for function in $bound; do
        grep -qw "$function" <<<"$exports" || { echo "$(basename "$1") lacks $function, which $2 looks up"; exit 1; }
      done
      echo "$(basename "$1") exports all $(wc -w <<<"$bound") functions that the game looks up"
    }

    # A library must not ask for a newer glibc than intended, nor look for others in the Nix store of this machine.
    requirePortable() {
      local name newest
      name=$(basename "$1")
      newest=$(llvm-objdump -T "$1" | grep -oP '\(GLIBC_\K[0-9.]+' | sort -Vu | tail -n 1)
      [ "$(printf '%s\n' "$newest" ${portable.cc.glibc} | sort -V | tail -n 1)" = ${portable.cc.glibc} ] \
        || { echo "$name needs glibc $newest, which is newer than ${portable.cc.glibc}"; exit 1; }
      ! llvm-readelf -d "$1" | grep -q "$NIX_STORE" \
        || { echo "$name looks for other libraries in $NIX_STORE"; exit 1; }
      echo "$name needs glibc $newest"
    }

    mkdir -p "$out/licenses"
    ${lib.concatStrings (lib.mapAttrsToList (file: library: ''
      ln -s ${library.source} "$out/${file}"
      ${lib.optionalString (system == "linux") ''requirePortable "$out/${file}"''}
      ${lib.optionalString (library ? bindings) ''requireExports "$out/${file}" ${library.bindings}''}
    '') libraries)}
    ${lib.concatStrings (lib.mapAttrsToList (name: source: ''
      cp -r ${source} "$out/licenses/${name}"
    '') licences)}

    # NGX reports driver support separately from the SDK release bundled alongside it.
    echo "${if system == "linux" then ngx.version else ngxWindows.version}" > "$out/dlss-sdk-version"

    # Names this very folder, so that the game can tell whether it has unpacked it already.
    basename "$out" > "$out/version"
  '';
in
{
  linux = folder "linux"
    {
      "libNRD.so" = { source = "${nrd}/lib/libNRD.so"; bindings = bindings.nrd; };
      "amd_fidelityfx_upscaler_vk.so" = {
        source = "${fsr4up}/lib/amd_fidelityfx_upscaler_vk.so";
        bindings = bindings.fsr;
      };
      "amd_fidelityfx_framegeneration_vk.so" = {
        source = "${fsr4fg}/lib/amd_fidelityfx_framegeneration_vk.so";
        bindings = bindings.fsr;
      };
      "amd_fidelityfx_vk.so" = { source = "${fsr3}/lib/amd_fidelityfx_vk.so"; bindings = bindings.fsr; };
      "libnvsdk_ngx.so" = { source = "${ngx}/lib/libnvsdk_ngx.so"; bindings = bindings.dlss; };
      # NGX looks its features up by these exact versioned names.
      "libnvidia-ngx-dlss.so.${ngx.version}".source = "${ngx}/lib/libnvidia-ngx-dlss.so.${ngx.version}";
      "libnvidia-ngx-dlssd.so.${ngx.version}".source = "${ngx}/lib/libnvidia-ngx-dlssd.so.${ngx.version}";
      "libnvidia-ngx-dlssg.so.${ngx.version}".source = "${ngx}/lib/libnvidia-ngx-dlssg.so.${ngx.version}";
    }
    {
      "nrd" = "${nrd}/share/licenses/nrd";
      "fsr4up-vk" = "${fsr4up}/share/licenses/fsr4up-vk";
      "fsr4fg-vk" = "${fsr4fg}/share/licenses/fsr4fg-vk";
      "fidelityfx-sdk" = "${fsr3}/share/licenses/fidelityfx-fsr3-vk";
      "nvidia-ngx" = "${ngx}/share/licenses/nvidia-ngx";
    };

  # AMD's own signed libraries hold FSR 4 and FSR 3.1 each.
  windows = folder "windows"
    {
      "NRD.dll" = { source = "${nrdWindows}/lib/NRD.dll"; bindings = bindings.nrd; };
      "amd_fidelityfx_upscaler_vk.dll" = { source = fsrWindows.upscaler; bindings = bindings.fsr; };
      "amd_fidelityfx_framegeneration_vk.dll" = { source = fsrWindows.frameGeneration; bindings = bindings.fsr; };
      "nvsdk_ngx.dll" = { source = "${ngxWindows}/lib/nvsdk_ngx.dll"; bindings = bindings.dlss; };
      "nvngx_dlss.dll".source = "${ngxWindows}/lib/nvngx_dlss.dll";
      "nvngx_dlssd.dll".source = "${ngxWindows}/lib/nvngx_dlssd.dll";
      "nvngx_dlssg.dll".source = "${ngxWindows}/lib/nvngx_dlssg.dll";
    }
    {
      "nrd" = "${nrdWindows}/share/licenses/nrd";
      "fidelityfx-sdk" = "${fsr3}/share/licenses/fidelityfx-fsr3-vk";
      "nvidia-ngx" = "${ngxWindows}/share/licenses/nvidia-ngx";
    };
}

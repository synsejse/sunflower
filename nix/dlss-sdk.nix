# NVIDIA's DLSS SDK, of which linux/ngx.nix and windows/ngx.nix take their files. The SDK is a repository of binaries,
# so each file is fetched by itself.
#
# NVIDIA's DLSS licence is not free: the SDK may only be passed on inside an application, never on its own.
{ fetchurl }:

rec {
  version = "310.9.16";

  file = path: hash: fetchurl {
    url = "https://raw.githubusercontent.com/NVIDIA/DLSS/v${version}/${path}";
    inherit hash;
  };

  licence = file "LICENSE.txt" "sha256-1CFuOevvX5tQpnEuuze+61N5hipnczqZmcZR8hWSqvA=";
}

# NVIDIA's shader library for ReSTIR, RTXDI, which our Slang shaders include. It is headers only, so nothing is built
# here: shell.nix hands the folder to build.gradle, and slangc compiles it into our SPIR-V.
#
# Distributed under the NVIDIA RTX SDKs license like NRD: inside an application, not as source. So the headers stay out
# of this repository, and the licence goes into every jar.
{ runCommand
, fetchFromGitHub
}:

let
  rtxdi = fetchFromGitHub {
    owner = "NVIDIA-RTX";
    repo = "RTXDI-Library";
    # RTXDI 3.2
    rev = "b67f61cd0bfa6792acbf5429bb29a68ee5cdd808";
    hash = "sha256-IuzoFHgIpsKaa9J6cirQn90eSt6WtWDv8Nou7Bpwyzo=";
  };
in
runCommand "sunflower-rtx-shaders" { } ''
  mkdir -p "$out/include"
  cp -r ${rtxdi}/Include/Rtxdi "$out/include/Rtxdi"
  install -Dm644 ${rtxdi}/LICENSE.txt "$out/licenses/rtxdi/LICENSE.txt"
''

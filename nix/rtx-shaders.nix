# NVIDIA's shader libraries that our Slang shaders include: RTXDI for ReSTIR and SHaRC for the radiance cache. They are
# headers only, so nothing is built here: shell.nix hands the folder to build.gradle, and slangc compiles them into our
# SPIR-V.
#
# Distributed under the NVIDIA RTX SDKs license like NRD: inside an application, not as source. So the headers stay out
# of this repository, and the licences go into every jar.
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
  sharc = fetchFromGitHub {
    owner = "NVIDIA-RTX";
    repo = "SHARC";
    # SHaRC 1.8.3
    rev = "4e21b585c33c83d723ca9a1e11bbb1090d145793";
    hash = "sha256-KCx+UVRazEGLi6G4iJWNXQlBn6of125xHjlF+FRO0Tc=";
  };
in
runCommand "sunflower-rtx-shaders" { } ''
  mkdir -p "$out/include"
  cp -r ${rtxdi}/Include/Rtxdi "$out/include/Rtxdi"
  cp -r ${sharc}/include "$out/include/Sharc"
  install -Dm644 ${rtxdi}/LICENSE.txt "$out/licenses/rtxdi/LICENSE.txt"
  install -Dm644 ${sharc}/License.md "$out/licenses/sharc/License.md"
''

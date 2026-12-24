# A build environment for libraries that also load on Linux systems older than the one that builds them. GCC would have
# them ask for the glibc and libstdc++ of nixpkgs, which are newer than those of most distributions. Zig brings Clang
# with the interface of older glibcs, and puts its C++ library into what it links.
{ stdenv
, overrideCC
, runCommand
, writeShellScript
, zig
}:

let
  # What prebuilt programs for Linux commonly ask for (manylinux_2_28), from 2018.
  glibc = "2.28";

  compiler = language: writeShellScript "zig-${language}" ''
    export ZIG_GLOBAL_CACHE_DIR="$TMPDIR/zig-cache"
    exec ${zig}/bin/zig ${language} -target x86_64-linux-gnu.${glibc} "$@"
  '';
in
overrideCC stdenv (runCommand "zig-cc-glibc-${glibc}"
  {
    passthru = {
      inherit glibc;
      isClang = true;
      targetPrefix = "";
    };
  } ''
  mkdir -p $out/bin $out/nix-support
  ln -s ${compiler "cc"} $out/bin/cc
  ln -s ${compiler "c++"} $out/bin/c++
  for tool in ar ranlib strip; do
    ln -s ${stdenv.cc.bintools.bintools}/bin/$tool $out/bin/$tool
  done

  # Zig doesn't look at the flags that nixpkgs passes on for the headers of dependencies.
  cat > $out/nix-support/setup-hook <<'EOF'
  export CC=cc CXX=c++ AR=ar RANLIB=ranlib STRIP=strip
  addIncludes() {
    [ ! -d "$1/include" ] || export CPATH="''${CPATH:+$CPATH:}$1/include"
  }
  addEnvHooks "$hostOffset" addIncludes
  EOF
'')

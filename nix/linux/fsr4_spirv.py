"""Makes the shaders of AMD's FSR 4 pass Vulkan's validation on Mesa, for fsr4up.nix and fsr4fg.nix.

The setup.py of either port picks AMD's SPIR-V modules out of the DLL by their hashes, which is where it calls
made_valid, so that the modules are still the ones it knows.
"""
import re
import subprocess


def without_dead_image_stores(source):
    """Some kernels of the upscaler store image handles into locals that nothing reads, which Vulkan forbids
    (VUID-StandaloneSpirv-OpTypeImage-06924). Only stores to a local with no other use are dropped."""
    images = set(re.findall(r"^(%\d+) = OpTypeImage ", source, re.M))
    pointers = {pointer for pointer, pointee in re.findall(r"^(%\d+) = OpTypePointer Function (%\d+)$", source, re.M)
                if pointee in images}

    for variable, pointer in re.findall(r"^(%\d+) = OpVariable (%\d+) Function$", source, re.M):
        if pointer not in pointers:
            continue
        without_stores = re.sub(rf"^OpStore {variable} %\d+\n", "", source, flags=re.M)
        if len(re.findall(rf"{variable}\b", without_stores)) == 1:
            source = without_stores
    return source


def opaque_rgb_writes(source):
    """The upscaler writes three components to images of four (VUID-RuntimeSpirv-OpImageWrite-08795). They get an
    alpha of 1."""
    vectors = {(scalar, count): vector for vector, scalar, count in
               re.findall(r"^(%\d+) = OpTypeVector (%\d+) ([34])$", source, re.M)}
    rgb = {vector: scalar for (scalar, count), vector in vectors.items() if count == "3"}
    ones = {scalar: value for value, scalar in re.findall(r"^(%\d+) = OpConstant (%\d+) 1$", source, re.M)}
    types = dict(re.findall(r"^(%\d+) = Op\w+ (%\d+)", source, re.M))

    def expand(match):
        prefix, texel = match.groups()
        scalar = rgb.get(types.get(texel))
        if scalar is None:
            return match.group()
        rgba = f"%rgba_{texel[1:]}_{match.start()}"
        return (f"{rgba} = OpCompositeConstruct {vectors[scalar, '4']} {texel} {ones[scalar]}\n"
                f"{prefix}{rgba}")

    return re.sub(r"^(OpImageWrite %\d+ %\d+ )(%\d+)", expand, source, flags=re.M)


def made_valid(blob, *, upscaler=False):
    """One SPIR-V module as the port is to embed it, checked by spirv-val if it was changed."""
    converts_matrices = b"SPV_NV_cooperative_matrix2" in blob
    if not converts_matrices and not (upscaler and b"fsr_rcas_pass" in blob):
        return blob

    # The networks convert between matrices of different uses with NVIDIA's extension, which RADV doesn't have. It
    # has the same instruction through the extension of no vendor, see RayTracingFeatures.FSR_4_ON_LINUX.
    source = subprocess.check_output(["spirv-dis", "--raw-id", "--no-indent", "-"], input=blob).decode()
    source = source.replace("OpCapability CooperativeMatrixConversionsNV",
                            "OpCapability CooperativeMatrixConversionsEXT")
    source = source.replace('OpExtension "SPV_NV_cooperative_matrix2"',
                            'OpExtension "SPV_EXT_cooperative_matrix_maintenance1"')

    source = without_dead_image_stores(source)
    if upscaler:
        source = opaque_rgb_writes(source)

    # Bytes 5 and 6 of a module are the minor and major version of its SPIR-V.
    version = f"spv{blob[6]}.{blob[5]}"
    result = subprocess.check_output(["spirv-as", "--preserve-numeric-ids", "--target-env", version, "-o", "-", "-"],
                                     input=source.encode())
    subprocess.run(["spirv-val", "--target-env", "vulkan1.3", "-"], input=result, check=True)
    return result

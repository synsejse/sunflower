# Builds AMD's ffx-api library from FidelityFX SDK 1.1.4 for Linux, with the Vulkan backend and only the FSR 3.1 upscaler
# and frame generation (frame interpolation + optical flow) providers. AMD's own CMake files only drive Visual Studio,
# so this file replaces them; nix/fsr3.nix copies it into the root of the SDK's source.
#
# The shaders go through AMD's shader compiler, FidelityFX_SC, built here from the SDK's source for its GLSL path only. It
# calls glslangValidator for every permutation and writes the headers with SPIR-V and reflection that the backend
# includes. The permutation options are those of the SDK's CMakeCompile*Shaders.txt files.

cmake_minimum_required(VERSION 3.21)
project(amd_fidelityfx_vk LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(Vulkan REQUIRED COMPONENTS glslangValidator)
find_package(Threads REQUIRED)

set(SDK ${CMAKE_CURRENT_SOURCE_DIR}/sdk)
set(API ${CMAKE_CURRENT_SOURCE_DIR}/ffx-api)
set(GPU ${SDK}/include/FidelityFX/gpu)
set(VK_SHADERS ${SDK}/src/backends/vk/shaders)
set(SHADER_HEADERS ${CMAKE_CURRENT_BINARY_DIR}/shaders)

# The shader compiler, which runs on the build machine.
set(SC ${SDK}/tools/ffx_shader_compiler)
add_executable(FidelityFX_SC
    ${SC}/src/ffx_sc.cpp
    ${SC}/src/glsl_compiler.cpp
    ${SC}/src/utils.cpp
    ${SC}/libs/MD5/md5.cpp
    ${SC}/libs/SPIRV-Reflect/spirv_reflect.c
    ${SC}/libs/tiny-process-library/process.cpp
    ${SC}/libs/tiny-process-library/process_unix.cpp)
target_include_directories(FidelityFX_SC PRIVATE
    ${SC}/src ${SC}/libs/MD5 ${SC}/libs/SPIRV-Reflect ${SC}/libs/tiny-process-library)
target_link_libraries(FidelityFX_SC PRIVATE Threads::Threads)

# What CMakeShaders*.txt of the Vulkan backend add for every GLSL shader.
set(GLSL_ARGS -compiler=glslang -glslangexe=${Vulkan_GLSLANG_VALIDATOR_EXECUTABLE}
    -e CS --target-env vulkan1.2 -S comp -Os -DFFX_GLSL=1 -reflection -deps=gcc -DFFX_GPU=1)

set(PERMUTATION_HEADERS)

# One header set per shader and per variant, named as the blob accessors include them: wave32 or wave64, 32 or 16-bit.
# Permutation options are written as -DNAME=0|1 here and handed to FidelityFX_SC as -DNAME={0,1} by sh -c, quoted,
# because the shell that runs build commands may expand braces.
function(compile_shaders component)
    cmake_parse_arguments(ARG "" "" "ARGS;OPTIONS;SHADERS" ${ARGN})

    set(options)
    foreach(option ${ARG_OPTIONS})
        list(APPEND options "'-D${option}={0,1}'")
    endforeach()
    list(JOIN options " " options)

    foreach(shader ${ARG_SHADERS})
        set(source ${VK_SHADERS}/${component}/${shader}.glsl)
        foreach(variant "" _wave64 _16bit _wave64_16bit)
            if(variant MATCHES "16bit")
                set(half 1)
            else()
                set(half 0)
            endif()
            set(header ${SHADER_HEADERS}/${shader}${variant}_permutations.h)
            set(command $<TARGET_FILE:FidelityFX_SC> ${GLSL_ARGS} ${ARG_ARGS} -name=${shader}${variant} -DFFX_HALF=${half}
                -I${GPU} -I${GPU}/${component} -output=${SHADER_HEADERS} ${source})
            list(JOIN command " " command)
            add_custom_command(
                OUTPUT ${header}
                COMMAND sh -c "${command} ${options}"
                DEPENDS FidelityFX_SC ${source}
                DEPFILE ${header}.d
                VERBATIM)
            list(APPEND PERMUTATION_HEADERS ${header})
        endforeach()
    endforeach()

    set(PERMUTATION_HEADERS ${PERMUTATION_HEADERS} PARENT_SCOPE)
endfunction()

# sdk/include/FidelityFX/gpu/fsr3upscaler/CMakeCompileFSR3UpscalerShaders.txt
compile_shaders(fsr3upscaler
    ARGS
        -DFFX_FSR3UPSCALER_OPTION_UPSAMPLE_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FSR3UPSCALER_OPTION_ACCUMULATE_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FSR3UPSCALER_OPTION_REPROJECT_SAMPLERS_USE_DATA_HALF=1
        -DFFX_FSR3UPSCALER_OPTION_POSTPROCESSLOCKSTATUS_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FSR3UPSCALER_OPTION_UPSAMPLE_USE_LANCZOS_TYPE=2
    OPTIONS
        FFX_FSR3UPSCALER_OPTION_REPROJECT_USE_LANCZOS_TYPE
        FFX_FSR3UPSCALER_OPTION_HDR_COLOR_INPUT
        FFX_FSR3UPSCALER_OPTION_LOW_RESOLUTION_MOTION_VECTORS
        FFX_FSR3UPSCALER_OPTION_JITTERED_MOTION_VECTORS
        FFX_FSR3UPSCALER_OPTION_INVERTED_DEPTH
        FFX_FSR3UPSCALER_OPTION_APPLY_SHARPENING
    SHADERS
        ffx_fsr3upscaler_accumulate_pass
        ffx_fsr3upscaler_autogen_reactive_pass
        ffx_fsr3upscaler_debug_view_pass
        ffx_fsr3upscaler_luma_instability_pass
        ffx_fsr3upscaler_luma_pyramid_pass
        ffx_fsr3upscaler_prepare_inputs_pass
        ffx_fsr3upscaler_prepare_reactivity_pass
        ffx_fsr3upscaler_rcas_pass
        ffx_fsr3upscaler_shading_change_pass
        ffx_fsr3upscaler_shading_change_pyramid_pass)

# sdk/include/FidelityFX/gpu/frameinterpolation/CMakeCompileFrameinterpolationShaders.txt
compile_shaders(frameinterpolation
    ARGS
        -DFFX_FRAMEINTERPOLATION_OPTION_UPSAMPLE_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FRAMEINTERPOLATION_OPTION_ACCUMULATE_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FRAMEINTERPOLATION_OPTION_REPROJECT_SAMPLERS_USE_DATA_HALF=1
        -DFFX_FRAMEINTERPOLATION_OPTION_POSTPROCESSLOCKSTATUS_SAMPLERS_USE_DATA_HALF=0
        -DFFX_FRAMEINTERPOLATION_OPTION_UPSAMPLE_USE_LANCZOS_TYPE=2
    OPTIONS
        FFX_FRAMEINTERPOLATION_OPTION_LOW_RES_MOTION_VECTORS
        FFX_FRAMEINTERPOLATION_OPTION_JITTER_MOTION_VECTORS
        FFX_FRAMEINTERPOLATION_OPTION_INVERTED_DEPTH
    SHADERS
        ffx_frameinterpolation_compute_game_vector_field_inpainting_pyramid_pass
        ffx_frameinterpolation_compute_inpainting_pyramid_pass
        ffx_frameinterpolation_debug_view_pass
        ffx_frameinterpolation_disocclusion_mask_pass
        ffx_frameinterpolation_game_motion_vector_field_pass
        ffx_frameinterpolation_inpainting_pass
        ffx_frameinterpolation_optical_flow_vector_field_pass
        ffx_frameinterpolation_pass
        ffx_frameinterpolation_reconstruct_and_dilate_pass
        ffx_frameinterpolation_reconstruct_previous_depth_pass
        ffx_frameinterpolation_setup_pass)

# sdk/include/FidelityFX/gpu/opticalflow/CMakeCompileOpticalflowShaders.txt
compile_shaders(opticalflow
    OPTIONS
        FFX_OPTICALFLOW_OPTION_HDR_COLOR_INPUT
    SHADERS
        ffx_opticalflow_prepare_luma_pass
        ffx_opticalflow_compute_luminance_pyramid_pass
        ffx_opticalflow_generate_scd_histogram_pass
        ffx_opticalflow_compute_scd_divergence_pass
        ffx_opticalflow_compute_optical_flow_advanced_pass_v5
        ffx_opticalflow_filter_optical_flow_pass_v5
        ffx_opticalflow_scale_optical_flow_advanced_pass_v5)

add_custom_target(shaders DEPENDS ${PERMUTATION_HEADERS})

# The library. The frame generation swapchain (sdk/src/backends/vk/FrameInterpolationSwapchain and its provider) is left
# out: it is Win32 code, and the caller presents generated frames itself.
add_library(amd_fidelityfx_vk SHARED
    ${API}/src/ffx_api.cpp
    ${API}/src/ffx_provider.cpp
    ${API}/src/backends.cpp
    ${API}/src/validation.cpp
    ${API}/src/ffx_provider_fsr3upscale.cpp
    ${API}/src/ffx_provider_framegeneration.cpp
    ${SDK}/src/components/fsr3upscaler/ffx_fsr3upscaler.cpp
    ${SDK}/src/components/frameinterpolation/ffx_frameinterpolation.cpp
    ${SDK}/src/components/opticalflow/ffx_opticalflow.cpp
    ${SDK}/src/shared/ffx_assert.cpp
    ${SDK}/src/shared/ffx_breadcrumbs_list.cpp
    ${SDK}/src/shared/ffx_message.cpp
    ${SDK}/src/shared/ffx_object_management.cpp
    ${SDK}/src/backends/shared/ffx_shader_blobs.cpp
    ${SDK}/src/backends/shared/blob_accessors/ffx_fsr3upscaler_shaderblobs.cpp
    ${SDK}/src/backends/shared/blob_accessors/ffx_frameinterpolation_shaderblobs.cpp
    ${SDK}/src/backends/shared/blob_accessors/ffx_opticalflow_shaderblobs.cpp
    ${SDK}/src/backends/vk/ffx_vk.cpp)
add_dependencies(amd_fidelityfx_vk shaders)

target_include_directories(amd_fidelityfx_vk PRIVATE
    ${API}/include
    ${SDK}/include
    ${SDK}/src/components
    ${SDK}/src/shared
    ${SDK}/src/backends/shared
    ${SHADER_HEADERS})

# ffx-api/CMakeLists.txt and sdk/src/backends/vk/CMakeLists.txt, minus the providers not built here.
target_compile_definitions(amd_fidelityfx_vk PRIVATE
    FFX_BACKEND_VK FFX_FSR3 FFX_FSR3UPSCALER FFX_FI FFX_OF FFX_API_NO_FSR2 FFX_API_NO_FGSWAPCHAIN
    FFXDLL_VERSION_MAJOR=1 FFXDLL_VERSION_MINOR=0 FFXDLL_VERSION_PATCH=1 FFXDLL_VERSION_API=VK CI_PIPELINE_ID=0
    _UNICODE UNICODE)

# Only the five ffx functions are exported.
set_target_properties(amd_fidelityfx_vk PROPERTIES
    PREFIX ""
    C_VISIBILITY_PRESET hidden
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON)
target_link_options(amd_fidelityfx_vk PRIVATE -Wl,--no-undefined)
# The backend calls a few instance-level functions, like vkGetPhysicalDeviceProperties2, through the loader. The game's
# process has libvulkan.so.1 loaded already, and the dynamic linker hands out that one.
target_link_libraries(amd_fidelityfx_vk PRIVATE Vulkan::Vulkan Threads::Threads)

install(TARGETS amd_fidelityfx_vk LIBRARY DESTINATION lib)

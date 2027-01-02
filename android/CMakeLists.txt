cmake_minimum_required(VERSION 3.20)
project(OutRunAndroid LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(OR2_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/..")
set(SDL_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/extern/sdl2")

add_compile_definitions(
    ANDROID=1
    __ANDROID__=1
    OR2_ANDROID=1
    OR2_X87_FAST=1
    OR2_HAVE_VORBIS=1
    OR2_VULKAN=1
    OR2_PS5_VULKAN=1
    OR2_PS5_RELAY=1
    OR2_ENHANCEMENTS=1
)

# Core engine sources
file(GLOB OR2_DRIVING_SOURCES "${OR2_ROOT}/src/driving/*.cpp")
file(GLOB OR2_PLATFORM_SOURCES "${OR2_ROOT}/src/platform/*.cpp")
list(FILTER OR2_PLATFORM_SOURCES EXCLUDE REGEX ".*/render_capture_jpeg\\.cpp$")
file(GLOB OR2_SYSTEM_SOURCES "${OR2_ROOT}/src/system/*.cpp")
file(GLOB OR2_RUNTIME_SOURCES "${OR2_ROOT}/src/runtime/*.cpp")
file(GLOB OR2_ENHANCEMENT_SOURCES "${OR2_ROOT}/src/enhancements/*.cpp")
list(FILTER OR2_ENHANCEMENT_SOURCES EXCLUDE REGEX ".*_(vulkan)\\.cpp$")

include("${OR2_ROOT}/src/render/common_sources.cmake")

set(OR2_CORE_SOURCES
    ${OR2_DRIVING_SOURCES}
    ${OR2_PLATFORM_SOURCES}
    ${OR2_SYSTEM_SOURCES}
    ${OR2_RUNTIME_SOURCES}
    ${OR2_ENHANCEMENT_SOURCES}
    ${OR2_COMMON_RENDER_SOURCES}
    "${OR2_ROOT}/src/asset_views.cpp"
    "${OR2_ROOT}/src/pc_pmt.cpp"
    "${OR2_ROOT}/src/ports/pecompact_memory.cpp"
    "${OR2_ROOT}/src/input/dual_sense.cpp"
    "${OR2_ROOT}/src/input/runtime_adapter.cpp"
)

# Vulkan and platform glue
set(OR2_PLATFORM_GLUE
    "${OR2_ROOT}/ps5/source/audio.cpp"
    "${OR2_ROOT}/ps5/source/platform_api.cpp"
    "${OR2_ROOT}/ps5/source/renderer.cpp"
    "${OR2_ROOT}/ps5/source/setup_display.cpp"
    "${OR2_ROOT}/ps5/source/storage.cpp"
    "${OR2_ROOT}/src/render/vulkan/vk_api.cpp"
    "${OR2_ROOT}/src/render/vulkan/vk_context.cpp"
    "${OR2_ROOT}/src/render/vulkan/vk_d3d9.cpp"
    "${OR2_ROOT}/src/render/vulkan/vk_display.cpp"
    "${OR2_ROOT}/src/render/d3d9_relay.cpp"
    "${OR2_ROOT}/ps5/source/sdl_backend.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/source/stb_vorbis.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/source/pack_http.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/source/main.cpp"
)

find_package(Python3 COMPONENTS Interpreter REQUIRED)
find_program(OR2_GLSLC NAMES glslc HINTS "${ANDROID_NDK}/shader-tools/windows-x86_64" "${ANDROID_NDK}/shader-tools/linux-x86_64" "${ANDROID_NDK}/shader-tools/darwin-x86_64" REQUIRED)
find_program(OR2_SPIRV_VAL NAMES spirv-val HINTS "${ANDROID_NDK}/shader-tools/windows-x86_64" "${ANDROID_NDK}/shader-tools/linux-x86_64" "${ANDROID_NDK}/shader-tools/darwin-x86_64" REQUIRED)
find_program(OR2_SPIRV_OPT NAMES spirv-opt HINTS "${ANDROID_NDK}/shader-tools/windows-x86_64" "${ANDROID_NDK}/shader-tools/linux-x86_64" "${ANDROID_NDK}/shader-tools/darwin-x86_64" REQUIRED)

set(OR2_VK_DIR "${OR2_ROOT}/src/render/vulkan")
set(OR2_ANDROID_VK_SHADERS "${CMAKE_CURRENT_BINARY_DIR}/generated/pc_vk_shaders.hpp")
set(OR2_VK_PIPELINE_STATES "${OR2_ROOT}/ps5/title/vulkan_pipeline_states.zlib")
add_custom_command(OUTPUT "${OR2_ANDROID_VK_SHADERS}"
    COMMAND "${Python3_EXECUTABLE}" "${OR2_ROOT}/tools/compile_vulkan_shaders.py" "${OR2_ANDROID_VK_SHADERS}"
        --compiler "${OR2_GLSLC}" --validator "${OR2_SPIRV_VAL}" --optimizer "${OR2_SPIRV_OPT}"
        --pipeline-states "${OR2_VK_PIPELINE_STATES}"
    DEPENDS "${OR2_ROOT}/tools/compile_vulkan_shaders.py" "${OR2_ROOT}/tools/fsr_vulkan_shaders.py" "${OR2_VK_PIPELINE_STATES}"
        "${OR2_VK_DIR}/vk_context.hpp" "${OR2_VK_DIR}/fxaa.frag" "${OR2_ROOT}/switch/shaders/pc_ffp_fsh.glsl"
        "${OR2_ROOT}/switch/shaders/pc_ps11_uber_fsh.glsl" "${OR2_ROOT}/switch/shaders/pc_ps14_uber_fsh.glsl"
        "${OR2_ROOT}/switch/shaders/pc_vs_uber_vsh.glsl" "${OR2_ROOT}/src/enhancements/fsr_build/frame_generation_stability.frag"
        "${OR2_ROOT}/switch/shaders/third_party/SMAA.hlsl"
)

add_library(main SHARED
    ${OR2_CORE_SOURCES}
    ${OR2_PLATFORM_GLUE}
    "${OR2_ANDROID_VK_SHADERS}"
)

target_include_directories(main PRIVATE
    "${CMAKE_CURRENT_BINARY_DIR}/generated"
    "${OR2_ROOT}/src"
    "${OR2_ROOT}/src/render/vulkan"
    "${OR2_ROOT}/ps5/source"
    "${CMAKE_CURRENT_SOURCE_DIR}/source"
    "${SDL_ROOT}/include"
)

target_compile_options(main PRIVATE
    -O3
    -ffp-contract=off
    -fno-fast-math
    -Wall
    -Wextra
    -Wno-unused-parameter
    -Wno-missing-field-initializers
    -Wno-unused-variable
)

# Import prebuilt SDL2
add_library(SDL2 SHARED IMPORTED)
set_target_properties(SDL2 PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/app/src/main/jniLibs/arm64-v8a/libSDL2.so"
)

find_library(VULKAN_LIB vulkan REQUIRED)
find_library(LOG_LIB log REQUIRED)
find_library(ANDROID_LIB android REQUIRED)
find_library(Z_LIB z REQUIRED)

target_link_libraries(main PRIVATE
    SDL2
    ${VULKAN_LIB}
    ${LOG_LIB}
    ${ANDROID_LIB}
    ${Z_LIB}
    m
)

# Optional AdrenoTools custom Vulkan driver loader (supports both Turnip & PanVK; no vendor check)
set(OR2_ADRENOTOOLS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/extern/adrenotools")
if(EXISTS "${OR2_ADRENOTOOLS_DIR}/CMakeLists.txt" AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(CMAKE_ANDROID_ARCH_ABI "${ANDROID_ABI}")
    set(BUILD_SHARED_LIBS OFF)
    add_subdirectory("${OR2_ADRENOTOOLS_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/adrenotools")
    target_compile_definitions(main PRIVATE OR2_HAVE_ADRENOTOOLS=1)
    target_include_directories(main PRIVATE "${OR2_ADRENOTOOLS_DIR}/include")
    target_link_libraries(main PRIVATE adrenotools)
endif()

target_link_options(main PRIVATE
    -Wl,-z,max-page-size=16384
)

cmake_minimum_required(VERSION 3.22)
project(qingying LANGUAGES C CXX)
include(ExternalProject)
set(QINGYING_OPTIMIZATION "O2" CACHE STRING "Native optimization level")
if(NOT QINGYING_OPTIMIZATION MATCHES "^O[23]$")
    message(FATAL_ERROR "QINGYING_OPTIMIZATION must be O2 or O3")
endif()
option(QINGYING_THIN_LTO "Enable ThinLTO for the application and LibRaw" OFF)
option(QINGYING_JPEG_SIMD_X86 "Enable x86_64 JPEG SIMD (requires NASM)" OFF)
set(jpeg_simd OFF)
if(ANDROID_ABI STREQUAL "arm64-v8a" OR (ANDROID_ABI STREQUAL "x86_64" AND QINGYING_JPEG_SIMD_X86))
    set(jpeg_simd ON)
endif()
file(TO_CMAKE_PATH "${RAW_DEPENDENCIES}" RAW_DEPENDENCIES)

set(raw "${RAW_DEPENDENCIES}/LibRaw")
set(jpeg "${RAW_DEPENDENCIES}/libjpeg-turbo")
file(READ "${raw}/Makefile.am" raw_make)
string(REGEX MATCH "lib_libraw_a_SOURCES = [^=]+" raw_sources "${raw_make}")
string(REGEX MATCHALL "src/[A-Za-z0-9_./-]+\\.cpp" raw_sources "${raw_sources}")
list(TRANSFORM raw_sources PREPEND "${raw}/")
add_library(raw STATIC ${raw_sources})
target_include_directories(raw PUBLIC "${raw}")
target_compile_options(raw PRIVATE "-${QINGYING_OPTIMIZATION}" -fvisibility=hidden)
set_target_properties(raw PROPERTIES POSITION_INDEPENDENT_CODE ON)

set(jpeg_build "${CMAKE_CURRENT_BINARY_DIR}/jpeg")
file(MAKE_DIRECTORY "${jpeg_build}")
ExternalProject_Add(jpeg_project
    SOURCE_DIR "${jpeg}"
    BINARY_DIR "${jpeg_build}"
    CMAKE_ARGS
        "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
        "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
        "-DANDROID_ABI=${ANDROID_ABI}"
        "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DENABLE_SHARED=OFF -DENABLE_STATIC=ON "-DWITH_SIMD=${jpeg_simd}" "-DREQUIRE_SIMD=${jpeg_simd}"
        -DWITH_TURBOJPEG=OFF -DWITH_TOOLS=OFF -DWITH_TESTS=OFF
    BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target jpeg-static --parallel 4
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS "${jpeg_build}/libjpeg.a")
add_library(jpeg_static STATIC IMPORTED)
set_target_properties(jpeg_static PROPERTIES IMPORTED_LOCATION "${jpeg_build}/libjpeg.a")
add_dependencies(jpeg_static jpeg_project)

include("${CMAKE_CURRENT_LIST_DIR}/photo-codecs.cmake")

add_library(qingying SHARED bridge.cpp legacy.cpp present_timestamps.cpp)
target_compile_features(qingying PRIVATE cxx_std_17)
target_compile_options(qingying PRIVATE "-${QINGYING_OPTIMIZATION}" -Wall -Wextra -fvisibility=hidden)
target_include_directories(qingying PRIVATE "${jpeg}/src" "${jpeg_build}" "${RAW_DEPENDENCIES}/stb"
    "${RAW_DEPENDENCIES}/openjpeg/src/lib/openjp2" "${CMAKE_CURRENT_BINARY_DIR}/openjpeg/src/lib/openjp2")
target_link_libraries(qingying PRIVATE raw tiff_static jpeg_static png_static lcms2 openjp2 jxl_dec jnigraphics z android EGL)

if(QINGYING_THIN_LTO)
    target_compile_options(raw PRIVATE -flto=thin)
    target_compile_options(qingying PRIVATE -flto=thin)
    target_link_options(qingying PRIVATE -flto=thin)
endif()

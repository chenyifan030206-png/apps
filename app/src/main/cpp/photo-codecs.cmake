set(tiff_build "${CMAKE_CURRENT_BINARY_DIR}/tiff")
set(TIFF_SOURCE "${RAW_DEPENDENCIES}/libtiff")
file(MAKE_DIRECTORY "${tiff_build}/libtiff")
ExternalProject_Add(tiff_project
    SOURCE_DIR "${TIFF_SOURCE}"
    BINARY_DIR "${tiff_build}"
    DEPENDS jpeg_project
    CMAKE_ARGS
        "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
        "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
        "-DANDROID_ABI=${ANDROID_ABI}"
        "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
        "-DJPEG_LIBRARY=${jpeg_build}/libjpeg.a"
        "-DJPEG_INCLUDE_DIR=${jpeg}/src"
        "-DCMAKE_C_FLAGS=-I${jpeg_build}"
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DBUILD_SHARED_LIBS=OFF -Dtiff-static=ON -Dtiff-tools=OFF -Dtiff-tests=OFF
        -Dtiff-contrib=OFF -Dtiff-docs=OFF -Dtiff-install=OFF -Dtiff-cxx=OFF
        -Djpeg-prefer-standard=ON -Djpeg=ON
    BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target tiff --parallel 4
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS "${tiff_build}/libtiff/libtiff.a")
add_library(tiff_static STATIC IMPORTED)
set_target_properties(tiff_static PROPERTIES
    IMPORTED_LOCATION "${tiff_build}/libtiff/libtiff.a"
    INTERFACE_INCLUDE_DIRECTORIES "${TIFF_SOURCE}/libtiff;${tiff_build}/libtiff")
add_dependencies(tiff_static tiff_project)

set(PNG_SHARED OFF CACHE BOOL "" FORCE)
set(PNG_STATIC ON CACHE BOOL "" FORCE)
set(PNG_TESTS OFF CACHE BOOL "" FORCE)
set(PNG_TOOLS OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory("${RAW_DEPENDENCIES}/libpng" png EXCLUDE_FROM_ALL)

set(LCMS2_BUILD_SHARED OFF CACHE BOOL "" FORCE)
set(LCMS2_BUILD_STATIC ON CACHE BOOL "" FORCE)
set(LCMS2_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LCMS2_BUILD_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory("${RAW_DEPENDENCIES}/Little-CMS" lcms EXCLUDE_FROM_ALL)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_STATIC_LIBS ON CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(BUILD_CODEC OFF CACHE BOOL "" FORCE)
add_subdirectory("${RAW_DEPENDENCIES}/openjpeg" openjpeg EXCLUDE_FROM_ALL)

set(JPEGXL_ENABLE_SKCMS ON CACHE BOOL "" FORCE)
foreach(feature TOOLS DEVTOOLS DOXYGEN MANPAGES BENCHMARK EXAMPLES JNI SJPEG OPENEXR TCMALLOC TRANSCODE_JPEG)
    set(JPEGXL_ENABLE_${feature} OFF CACHE BOOL "" FORCE)
endforeach()
set(HWY_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
set(HWY_ENABLE_EXAMPLES OFF CACHE BOOL "" FORCE)
set(HWY_ENABLE_CONTRIB OFF CACHE BOOL "" FORCE)
add_subdirectory("${RAW_DEPENDENCIES}/libjxl" jxl EXCLUDE_FROM_ALL)

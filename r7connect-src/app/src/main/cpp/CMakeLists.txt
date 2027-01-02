cmake_minimum_required(VERSION 3.22.1)
project(r7native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 第三方库全部静态链接，最终只产出一个 libnative.so
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

include(FetchContent)
include(ExternalProject)

# 依赖安装前缀（每个 ABI 独立 build 目录）
set(DEPS_PREFIX "${CMAKE_BINARY_DIR}/deps")
set(DEPS_INCLUDE "${DEPS_PREFIX}/include")
set(DEPS_LIB "${DEPS_PREFIX}/lib")

# 传给 ExternalProject 子构建的 Android 交叉编译参数
set(ANDROID_CROSS_ARGS
    -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
    -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
    -DANDROID_ABI=${ANDROID_ABI}
    -DANDROID_PLATFORM=${ANDROID_PLATFORM}
    -DANDROID_NDK=${ANDROID_NDK}
    -DCMAKE_BUILD_TYPE=Release
    -DANDROID_STL=c++_shared
    -DCMAKE_INSTALL_PREFIX=${DEPS_PREFIX}
    -DCMAKE_INSTALL_LIBDIR=lib
    -DCMAKE_INSTALL_INCLUDEDIR=include
)

# ---------------------------------------------------------------------------
# 取得 LibRaw 官方社区的 CMake 脚本（LibRaw 主仓库不含 CMakeLists.txt）
# 注意：只下载不做 add_subdirectory（用 FetchContent_Populate）
# ---------------------------------------------------------------------------
FetchContent_Declare(
    libraw_cmake
    GIT_REPOSITORY https://github.com/LibRaw/LibRaw-cmake.git
    GIT_TAG master
    GIT_SHALLOW TRUE
)
FetchContent_GetProperties(libraw_cmake)
if(NOT libraw_cmake_POPULATED)
    FetchContent_Populate(libraw_cmake)
endif()

# ---------------------------------------------------------------------------
# libjpeg-turbo 3.x（禁止 add_subdirectory，用 ExternalProject 独立构建）
# ---------------------------------------------------------------------------
ExternalProject_Add(libjpeg_turbo_ext
    GIT_REPOSITORY https://github.com/libjpeg-turbo/libjpeg-turbo.git
    GIT_TAG 3.0.3
    GIT_SHALLOW TRUE
    PREFIX "${CMAKE_BINARY_DIR}/ext/libjpeg_turbo"
    CMAKE_ARGS
        ${ANDROID_CROSS_ARGS}
        -DENABLE_SHARED=OFF
        -DENABLE_STATIC=ON
        -DWITH_TURBOJPEG=ON
        -DWITH_JAVA=OFF
        -DWITH_SIMD=OFF
)

# ---------------------------------------------------------------------------
# LibRaw 0.21.3（同样独立构建；PATCH 步骤注入 CMake 脚本）
# 不向 LibRaw 提供 JPEG（CR3 原始数据由内置 crx 解码器处理），JPEG 编码仍用 libjpeg-turbo
# ---------------------------------------------------------------------------
ExternalProject_Add(libraw_ext
    GIT_REPOSITORY https://github.com/LibRaw/LibRaw.git
    GIT_TAG 0.21.3
    GIT_SHALLOW TRUE
    PREFIX "${CMAKE_BINARY_DIR}/ext/libraw"
    DEPENDS libjpeg_turbo_ext
    PATCH_COMMAND ${CMAKE_COMMAND}
        -DLIBRAW_SRC=<SOURCE_DIR>
        -DLIBRAW_CMAKE_SRC=${libraw_cmake_SOURCE_DIR}
        -P ${CMAKE_SOURCE_DIR}/apply_libraw_cmake.cmake
    CMAKE_ARGS
        ${ANDROID_CROSS_ARGS}
        -DBUILD_SHARED_LIBS=OFF
        -DENABLE_OPENMP=OFF
        -DENABLE_LCMS=OFF
        -DENABLE_JASPER=OFF
        -DENABLE_EXAMPLES=OFF
        -DENABLE_RAWSPEED=OFF
        -DLIBRAW_INSTALL=ON
    INSTALL_COMMAND ${CMAKE_COMMAND}
        -DDEPS_LIB=${DEPS_LIB}
        -DBINARY_DIR=<BINARY_DIR>
        -P ${CMAKE_SOURCE_DIR}/install_libraw.cmake
)

# ---------------------------------------------------------------------------
# 本应用原生库
# ---------------------------------------------------------------------------
add_library(r7native SHARED
    native_bridge.cpp
    raw_decoder.cpp
    lut_engine.cpp
    jpeg_encoder.cpp
)

target_include_directories(r7native PRIVATE
    ${CMAKE_SOURCE_DIR}
    ${DEPS_INCLUDE}
    "${CMAKE_BINARY_DIR}/ext/libraw/src/libraw_ext"
)

target_link_directories(r7native PRIVATE "${DEPS_LIB}")

target_link_libraries(r7native
    raw_norm        # install_libraw.cmake 规范化后的 LibRaw 静态库
    jpeg
    turbojpeg
    z
    log
)

add_dependencies(r7native libraw_ext)

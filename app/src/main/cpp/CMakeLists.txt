cmake_minimum_required(VERSION 3.22.1)
project(r7native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)

# 全部静态链接第三方库，最终只产出 libnative.so
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# ---------------------------------------------------------------------------
# libjpeg-turbo（提供 libjpeg 与 TurboJPEG）
# ---------------------------------------------------------------------------
set(ENABLE_SHARED OFF CACHE BOOL "" FORCE)
set(ENABLE_STATIC ON CACHE BOOL "" FORCE)
set(WITH_TURBOJPEG ON CACHE BOOL "" FORCE)
set(WITH_JAVA OFF CACHE BOOL "" FORCE)
FetchContent_Declare(
    libjpeg_turbo
    GIT_REPOSITORY https://github.com/libjpeg-turbo/libjpeg-turbo.git
    GIT_TAG        3.0.3
    GIT_SHALLOW    TRUE
)
FetchContent_MakeAvailable(libjpeg_turbo)

# ---------------------------------------------------------------------------
# LibRaw（CR2/CR3 解码）
# ---------------------------------------------------------------------------
set(LIBRAW_BUILD_SAMPLES OFF CACHE BOOL "" FORCE)
set(LIBRAW_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(ENABLE_LCMS OFF CACHE BOOL "" FORCE)      # 不引入 lcms2
set(ENABLE_JASPER OFF CACHE BOOL "" FORCE)    # 不引入 Jasper（JPEG2000）
# 让 LibRaw 复用刚编译好的 libjpeg-turbo（CR3 需要 lossless JPEG）
set(JPEG_INCLUDE_DIR "${libjpeg_turbo_SOURCE_DIR}" CACHE PATH "" FORCE)
set(JPEG_LIBRARY "jpeg-static" CACHE STRING "" FORCE)
FetchContent_Declare(
    libraw
    GIT_REPOSITORY https://github.com/LibRaw/LibRaw.git
    GIT_TAG        0.21.3
    GIT_SHALLOW    TRUE
)
FetchContent_MakeAvailable(libraw)

# ---------------------------------------------------------------------------
# 本应用原生库
# ---------------------------------------------------------------------------
add_library(r7native SHARED
    native_bridge.cpp
    raw_decoder.cpp
    lut_engine.cpp
    jpeg_encoder.cpp
)

target_include_directories(r7native PRIVATE ${CMAKE_SOURCE_DIR})

target_link_libraries(r7native
    raw                # LibRaw
    jpeg-static        # libjpeg
    turbojpeg-static   # TurboJPEG
    z                  # NDK zlib
    log
)

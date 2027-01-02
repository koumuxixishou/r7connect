# 供 ExternalProject 的 PATCH_COMMAND 调用：
# 把 LibRaw/LibRaw-cmake 仓库里的 CMakeLists.txt 与 cmake/ 模块复制进 LibRaw 源码根目录。
if(NOT DEFINED LIBRAW_SRC OR NOT DEFINED LIBRAW_CMAKE_SRC)
    message(FATAL_ERROR "apply_libraw_cmake.cmake 需要 -DLIBRAW_SRC=... 与 -DLIBRAW_CMAKE_SRC=...")
endif()
if(NOT EXISTS "${LIBRAW_CMAKE_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "LibRaw-cmake 脚本缺失：${LIBRAW_CMAKE_SRC}/CMakeLists.txt")
endif()

file(COPY "${LIBRAW_CMAKE_SRC}/CMakeLists.txt" DESTINATION "${LIBRAW_SRC}")
file(COPY "${LIBRAW_CMAKE_SRC}/cmake" DESTINATION "${LIBRAW_SRC}")
message(STATUS "已把 LibRaw-cmake 脚本复制到 ${LIBRAW_SRC}")

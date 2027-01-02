# 供 ExternalProject 的 INSTALL_COMMAND 调用：
# 1) 在 LibRaw 构建目录执行 install
# 2) 把生成的静态库统一复制为 ${DEPS_LIB}/libraw_norm.a，避免依赖 target 名/输出名
if(NOT DEFINED DEPS_LIB OR NOT DEFINED BINARY_DIR)
    message(FATAL_ERROR "install_libraw.cmake 需要 -DDEPS_LIB=... 与 -DBINARY_DIR=...")
endif()

execute_process(
    COMMAND "${CMAKE_COMMAND}" --build . --target install
    WORKING_DIRECTORY "${BINARY_DIR}"
    RESULT_VARIABLE rc
)
if(NOT rc EQUAL 0)
    message(FATAL_ERROR "LibRaw install 失败，exit=${rc}")
endif()

file(GLOB LIBS "${DEPS_LIB}/libraw*.a")
if(NOT LIBS)
    file(GLOB_RECURSE LIBS "${BINARY_DIR}/libraw*.a")
endif()
if(NOT LIBS)
    message(FATAL_ERROR "找不到 LibRaw 静态库（已搜索 ${DEPS_LIB} 与 ${BINARY_DIR}）")
endif()

# 优先可重入版本 libraw_r.a，其次 libraw.a，最后任意 libraw*.a
set(PICK "")
foreach(l ${LIBS})
    get_filename_component(n "${l}" NAME)
    if(n STREQUAL "libraw_r.a")
        set(PICK "${l}")
    endif()
endforeach()
if(PICK STREQUAL "")
    foreach(l ${LIBS})
        get_filename_component(n "${l}" NAME)
        if(n STREQUAL "libraw.a")
            set(PICK "${l}")
        endif()
    endforeach()
endif()
if(PICK STREQUAL "")
    list(GET LIBS 0 PICK)
endif()

configure_file("${PICK}" "${DEPS_LIB}/libraw_norm.a" COPYONLY)
message(STATUS "LibRaw 静态库已规范化为 ${DEPS_LIB}/libraw_norm.a（来源 ${PICK}）")

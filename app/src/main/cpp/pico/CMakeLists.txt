cmake_minimum_required(VERSION 3.18.1)
project(pico CXX ASM)

set(PICO_TABLES "${CMAKE_CURRENT_SOURCE_DIR}/../../assets/tables.bin" CACHE FILEPATH "Acoustic tables")
file(SHA256 "${PICO_TABLES}" tables_sha)
if(NOT tables_sha STREQUAL "a66d86ff93bdd67a6f28399376390f55622e87d46d5c7868e1d204ef4789d980")
    message(FATAL_ERROR "Unexpected tables.bin: ${tables_sha}")
endif()
configure_file("${PICO_TABLES}" "${CMAKE_CURRENT_BINARY_DIR}/out/tables.bin" COPYONLY)

add_library(pico SHARED core/engine.cpp core/tables.S route_a/route_a.cpp
    route_b/decoder.cpp route_b/hoa.cpp bridge/jni.cpp bridge/tracking.cpp)
set_source_files_properties(core/tables.S PROPERTIES
    COMPILE_FLAGS "-Wa,-I,${CMAKE_CURRENT_BINARY_DIR}")
target_include_directories(pico PRIVATE include core)
target_compile_features(pico PRIVATE cxx_std_20)
target_compile_options(pico PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-O3 -fno-math-errno -ffp-contract=fast -fvisibility=hidden -Wall -Wextra>)
target_link_options(pico PRIVATE -Wl,-z,defs,-z,now,-z,relro -Wl,--exclude-libs,ALL)
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(pico PRIVATE ${JNI_INCLUDE_DIRS})
endif()

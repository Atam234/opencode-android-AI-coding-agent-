cmake_minimum_required(VERSION 3.22)
project(opencode_local_ai LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)

# llama.cpp b13730 (MIT). Bump the commit and the hash together.
include(FetchContent)
FetchContent_Declare(
    llama
    URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/b9ecced53a90bd349b6769a10e58b0aaeb853ca3
    URL_HASH SHA256=eff178ccaa38d6123bdb54c3cae633a227346796f26d69551f4c5d815db5b876
    DOWNLOAD_EXTRACT_TIMESTAMP ON
)
FetchContent_MakeAvailable(llama)

add_library(local_engine STATIC local_engine.cpp)
target_link_libraries(local_engine PUBLIC llama)

if(ANDROID)
    add_library(opencode_local_ai SHARED local_engine_jni.cpp)
    target_link_libraries(opencode_local_ai PRIVATE local_engine log)
    target_link_options(opencode_local_ai PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
endif()

add_executable(local_engine_cli EXCLUDE_FROM_ALL local_engine_cli.cpp)
target_link_libraries(local_engine_cli PRIVATE local_engine)

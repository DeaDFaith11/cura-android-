cmake_minimum_required(VERSION 3.22.1)
project(CuraAndroidNative LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

get_filename_component(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(ENGINE_DIR "${REPO_ROOT}/vendor/curaengine-4.13.2")
set(DEPS_DIR "${REPO_ROOT}/vendor/deps")

# Source list extracted from the upstream CuraEngine 4.13.2 CMakeLists.txt.
include("${ENGINE_DIR}/android_sources.cmake")
list(TRANSFORM CURAENGINE_SOURCES PREPEND "${ENGINE_DIR}/")

add_library(curaengine STATIC
        ${CURAENGINE_SOURCES}
        "${ENGINE_DIR}/libs/clipper/clipper.cpp"
)

target_include_directories(curaengine PUBLIC
        "${ENGINE_DIR}/src"
        "${ENGINE_DIR}/include"
        "${ENGINE_DIR}/libs"
        "${ENGINE_DIR}/libs/clipper"
        "${DEPS_DIR}/rapidjson/include"
        "${DEPS_DIR}"
)

target_compile_definitions(curaengine PUBLIC
        CURA_ENGINE_VERSION="4.13.2-android"
)

# Upstream debug builds keep assert() enabled. A bad setting can abort the whole
# Android process from native code, which Java cannot catch. Validate inputs in
# Kotlin and compile the engine with asserts disabled.
target_compile_definitions(curaengine PRIVATE NDEBUG)

find_library(ANDROID_LOG_LIB log)

add_library(cura-android SHARED jni_bridge.cpp)
target_link_libraries(cura-android curaengine ${ANDROID_LOG_LIB})

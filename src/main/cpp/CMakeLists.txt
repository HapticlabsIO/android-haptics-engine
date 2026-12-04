cmake_minimum_required(VERSION 3.22.1)

# C for ogg, vorbis and sonic
project(hapticsengine LANGUAGES C CXX)

include(FetchContent)

# Disable tests for subprojects
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

FetchContent_Declare(ogg GIT_REPOSITORY https://github.com/xiph/ogg.git    GIT_TAG v1.3.5)
FetchContent_MakeAvailable(ogg)

# vorbis depends on ogg. When building for Android, vorbis's FindOgg.cmake
# often fails to find the ogg library we just built via FetchContent.
# We provide the variables it expects to satisfy find_package(Ogg).
set(OGG_INCLUDE_DIR "${ogg_SOURCE_DIR}/include;${ogg_BINARY_DIR}/include" CACHE PATH "" FORCE)
set(OGG_LIBRARY ogg CACHE STRING "" FORCE)
set(OGG_VERSION_STRING "1.3.5" CACHE STRING "" FORCE)

FetchContent_Declare(vorbis GIT_REPOSITORY https://github.com/xiph/vorbis.git    GIT_TAG v1.3.7)
FetchContent_MakeAvailable(vorbis)

# Sonic, which stretches audio in time as Android's MediaPlayer does, pinned to a
# commit as its last release is from 2016. It has no CMake build, so its library
# is defined here
FetchContent_Declare(sonic
    GIT_REPOSITORY https://github.com/waywardgeek/sonic.git
    GIT_TAG b93885dcb70aae50c6f76b0fe4e0868f029a077e
)
FetchContent_MakeAvailable(sonic)
add_library(sonic STATIC "${sonic_SOURCE_DIR}/sonic.c")
target_include_directories(sonic PUBLIC "${sonic_SOURCE_DIR}")
target_link_libraries(sonic PRIVATE m)

add_library(${PROJECT_NAME} SHARED OggVorbisWriter.cpp TimeStretcher.cpp)
target_compile_features(${PROJECT_NAME} PRIVATE cxx_std_17)
target_link_libraries(${PROJECT_NAME} PRIVATE vorbisenc vorbis ogg sonic)

cmake_minimum_required(VERSION 3.18.1)

project("panorama")

# Set the OpenCV SDK directory
set(OPENCV_SDK_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../opencv_sdk")

# Set include directory for OpenCV headers
include_directories("${OPENCV_SDK_DIR}/jni/include")

# Collect static libraries for OpenCV and its 3rdparty dependencies
file(GLOB OPENCV_STATIC_LIBS "${OPENCV_SDK_DIR}/staticlibs/${ANDROID_ABI}/*.a")
file(GLOB OPENCV_3RDPARTY_LIBS "${OPENCV_SDK_DIR}/3rdparty/libs/${ANDROID_ABI}/*.a")

# Enforce 16 KB page alignment for Android 15+ compatibility
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384")

# Declare our native panorama library
add_library(
        panorama-native
        SHARED
        native-lib.cpp)

# Link our native library with OpenCV static libraries and system libs
target_link_libraries(
        panorama-native
        -Wl,--start-group
        ${OPENCV_STATIC_LIBS}
        ${OPENCV_3RDPARTY_LIBS}
        -Wl,--end-group
        log
        z)

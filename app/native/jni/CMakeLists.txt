cmake_minimum_required(VERSION 3.22.1)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED True)

project(app_versta_translate_bridge)

set(SRC_DIR "${CMAKE_SOURCE_DIR}/src")
set(THIRD_PARTY_DIR "${CMAKE_SOURCE_DIR}/third_party")

set(OpenCV_DIR ${THIRD_PARTY_DIR}/opencv-mobile/sdk/native/jni)
find_package(OpenCV REQUIRED core imgproc video)

add_subdirectory(src)
add_subdirectory(third_party)

add_library(${CMAKE_PROJECT_NAME} SHARED ${SRC_FILES})

# The imported TinyASR target carries its build-time cargo step; the explicit
# dependency makes the archive exist before the bridge is linked.
add_dependencies(${CMAKE_PROJECT_NAME} tinyasr_build)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        $<BUILD_INTERFACE:${SRC_DIR}>
        $<BUILD_INTERFACE:${THIRD_PARTY_DIR}>
        $<BUILD_INTERFACE:${THIRD_PARTY_DIR}/mnn/include>
        ${OpenCV_INCLUDE_DIRS}
)

target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE
    -O3 -DNDEBUG)

if(ANDROID_ABI MATCHES "arm64|aarch64")
    target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE
        -march=armv8.2-a+dotprod+fp16)
endif()

target_link_options(${CMAKE_PROJECT_NAME} PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(
        ${CMAKE_PROJECT_NAME}
        log
        android
        GLESv2
        cld2
        leanmt
        whisper
        tinyasr
        MNN
        ${OpenCV_LIBS}
)

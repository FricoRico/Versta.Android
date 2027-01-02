include(cld2.cmake)

# Architecture-specific SIMD selection — done here in CMake (where
# ANDROID_ABI is reliable) instead of Gradle product-flavour arguments,
# which are subject to a shared-mutable-list bug in AGP 9.0.1 that leaks
# arguments between flavours.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(USE_NEON           ON  CACHE BOOL "" FORCE)
    set(LEANMT_ARM64_TUNE  ON  CACHE BOOL "" FORCE)
    set(ANDROID_ARM_NEON   ON  CACHE BOOL "" FORCE)
elseif(ANDROID_ABI MATCHES "^x86")
    set(USE_SSE2           ON  CACHE BOOL "" FORCE)
endif()

add_subdirectory(neon-sse neon-sse)

# MNN powers OCR and Supertonic 3 TTS; mnn.cmake is the single owner of its options.
include(mnn.cmake)

add_subdirectory(leanmt leanmt)

target_include_directories(leanmt PUBLIC
        ${CMAKE_CURRENT_BINARY_DIR}/leanmt/src
        ${CMAKE_CURRENT_SOURCE_DIR}/leanmt/src)

include(tinyasr.cmake)

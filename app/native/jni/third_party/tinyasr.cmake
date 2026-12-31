# TinyASR is a Rust crate with a C API, linked into the single bridge library
# as a static archive. The source is the dkaraush/tinyasr submodule pinned at
# c2e03f26442ab2e4b9e14c3919a85eede2f86d84; its own Cargo.toml declares
# `crate-type = ["rlib", "staticlib"]`, no dependencies, and the `c-api`
# feature. Cargo is located and its version checked at CMake configure time so
# a missing or wrong toolchain fails with an actionable message; the archive is
# rebuilt by an always-run target (`tinyasr_build.cmake`) so no source change
# is ever missed.
#
# The pin ships no Cargo.lock (upstream ignores it) and has an empty
# dependency set, so the driver resolves `--offline` without `--locked`.
# Cargo still writes a generated, upstream-ignored Cargo.lock into the
# submodule working tree. Never add a lock to the submodule or the repository.
#
# Per-ABI mapping lives here, where ANDROID_ABI is reliable. armeabi-v7a builds
# from Rust target thumbv7neon-linux-androideabi (plain armv7-linux-androideabi
# fails on the crate's NEON `vld1.32`/`vmov` intrinsics) while keeping the NDK
# clang triple armv7a-linux-androideabi. Cargo is invoked with the NDK
# clang/ar for the target; the Rust build uses the same per-ABI baseline as
# the shared bridge: +dotprod,+fp16 on arm64 and +avx2,+fma,+f16c on x86_64,
# with the baseline flags on armeabi-v7a and x86.
#
# Toolchain: the channel pinned in app/native/rust-toolchain.toml, via rustup.
# Missing or mismatched cargo/targets fail the build with an actionable
# message; nothing is stubbed, skipped or downloaded.

set(TINYASR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/tinyasr")
get_filename_component(TINYASR_NATIVE_DIR "${CMAKE_CURRENT_LIST_DIR}/../.." ABSOLUTE)
set(TINYASR_RUST_TOOLCHAIN "${TINYASR_NATIVE_DIR}/rust-toolchain.toml")
set(TINYASR_RUST_VERSION "1.101.0")
if(EXISTS "${TINYASR_RUST_TOOLCHAIN}")
    set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${TINYASR_RUST_TOOLCHAIN}")
    file(READ "${TINYASR_RUST_TOOLCHAIN}" tinyasr_toolchain)
    if(tinyasr_toolchain MATCHES "channel[ ]*=[ ]*\"([^\"]+)\"")
        set(TINYASR_RUST_VERSION "${CMAKE_MATCH_1}")
    endif()
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(TINYASR_RUST_TARGET "aarch64-linux-android")
    set(TINYASR_CLANG_TRIPLE "aarch64-linux-android")
    set(TINYASR_RUSTFLAGS "-Ctarget-feature=+dotprod,+fp16")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(TINYASR_RUST_TARGET "thumbv7neon-linux-androideabi")
    set(TINYASR_CLANG_TRIPLE "armv7a-linux-androideabi")
    set(TINYASR_RUSTFLAGS "")
elseif(ANDROID_ABI STREQUAL "x86")
    set(TINYASR_RUST_TARGET "i686-linux-android")
    set(TINYASR_CLANG_TRIPLE "i686-linux-android")
    set(TINYASR_RUSTFLAGS "")
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(TINYASR_RUST_TARGET "x86_64-linux-android")
    set(TINYASR_CLANG_TRIPLE "x86_64-linux-android")
    set(TINYASR_RUSTFLAGS "-Ctarget-feature=+avx2,+fma,+f16c")
else()
    message(FATAL_ERROR "TinyASR: unsupported ANDROID_ABI '${ANDROID_ABI}'")
endif()

if(DEFINED ANDROID_PLATFORM_LEVEL)
    set(TINYASR_API_LEVEL "${ANDROID_PLATFORM_LEVEL}")
elseif(ANDROID_PLATFORM MATCHES "android-([0-9]+)")
    set(TINYASR_API_LEVEL "${CMAKE_MATCH_1}")
else()
    set(TINYASR_API_LEVEL "28")
endif()
if(NOT TINYASR_API_LEVEL MATCHES "^[0-9]+$")
    set(TINYASR_API_LEVEL "28")
endif()

get_filename_component(TINYASR_NDK_BIN "${CMAKE_C_COMPILER}" DIRECTORY)
set(TINYASR_CLANG "${TINYASR_NDK_BIN}/${TINYASR_CLANG_TRIPLE}${TINYASR_API_LEVEL}-clang")
if(NOT EXISTS "${TINYASR_CLANG}")
    # Fall back to the compiler CMake already resolved (custom NDK layouts).
    set(TINYASR_CLANG "${CMAKE_C_COMPILER}")
endif()

# rustup installs its proxies under ~/.cargo/bin, which sandboxed shells often
# do not put on PATH. Hint it explicitly; never fall back to a distro cargo
# that would ignore the pinned toolchain.
find_program(TINYASR_CARGO cargo HINTS "$ENV{HOME}/.cargo/bin")
if(NOT TINYASR_CARGO)
    message(FATAL_ERROR
            "TinyASR needs Cargo from Rust ${TINYASR_RUST_VERSION}, but none was found "
            "(looked on PATH and in $ENV{HOME}/.cargo/bin). Install it with "
            "`rustup toolchain install ${TINYASR_RUST_VERSION} --profile minimal` as pinned in "
            "app/native/rust-toolchain.toml.")
endif()

# Never let rustup install on demand (offline builds must fail loudly).
set(ENV{RUSTUP_AUTO_INSTALL} "0")
execute_process(
        COMMAND "${TINYASR_CARGO}" --version
        WORKING_DIRECTORY "${TINYASR_NATIVE_DIR}"
        RESULT_VARIABLE tinyasr_cargo_result
        OUTPUT_VARIABLE tinyasr_cargo_out
        ERROR_VARIABLE tinyasr_cargo_err)
string(STRIP "${tinyasr_cargo_out}" tinyasr_cargo_out)
if(NOT tinyasr_cargo_result EQUAL 0 OR NOT tinyasr_cargo_out MATCHES "^cargo ${TINYASR_RUST_VERSION}( |$)")
    message(FATAL_ERROR
            "TinyASR needs Cargo ${TINYASR_RUST_VERSION} (run from app/native so rust-toolchain.toml applies), "
            "but `${TINYASR_CARGO} --version` reported '${tinyasr_cargo_out}${tinyasr_cargo_err}'. Install it with "
            "`rustup toolchain install ${TINYASR_RUST_VERSION} --profile minimal` as pinned in "
            "app/native/rust-toolchain.toml.")
endif()

if(NOT EXISTS "${TINYASR_DIR}/Cargo.toml")
    message(FATAL_ERROR
            "TinyASR submodule is missing at ${TINYASR_DIR}. "
            "Run `git submodule update --init app/native/jni/third_party/tinyasr`.")
endif()

set(TINYASR_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/tinyasr-target")
set(TINYASR_LIB "${TINYASR_TARGET_DIR}/${TINYASR_RUST_TARGET}/release/libtinyasr.a")

add_custom_target(tinyasr_build
        COMMAND "${CMAKE_COMMAND}"
                "-DTINYASR_DIR=${TINYASR_DIR}"
                "-DTINYASR_CARGO=${TINYASR_CARGO}"
                "-DTINYASR_RUST_VERSION=${TINYASR_RUST_VERSION}"
                "-DTINYASR_RUST_TARGET=${TINYASR_RUST_TARGET}"
                "-DTINYASR_RUSTFLAGS=${TINYASR_RUSTFLAGS}"
                "-DTINYASR_TARGET_DIR=${TINYASR_TARGET_DIR}"
                "-DTINYASR_OUTPUT=${TINYASR_LIB}"
                "-DTINYASR_LINKER=${TINYASR_CLANG}"
                "-DTINYASR_AR=${CMAKE_AR}"
                "-DTINYASR_WORKING_DIR=${TINYASR_NATIVE_DIR}"
                -P "${CMAKE_CURRENT_LIST_DIR}/tinyasr_build.cmake"
        BYPRODUCTS "${TINYASR_LIB}"
        WORKING_DIRECTORY "${TINYASR_NATIVE_DIR}"
        COMMENT "Building TinyASR ${TINYASR_RUST_TARGET} with Rust ${TINYASR_RUST_VERSION}"
        VERBATIM)

add_library(tinyasr STATIC IMPORTED GLOBAL)
set_target_properties(tinyasr PROPERTIES
        IMPORTED_LOCATION "${TINYASR_LIB}"
        INTERFACE_INCLUDE_DIRECTORIES "${TINYASR_DIR}/include")
add_dependencies(tinyasr tinyasr_build)

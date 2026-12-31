# Build-time driver for the TinyASR Rust static library. Invoked by
# tinyasr.cmake from an always-run target; Cargo itself was already located
# and version-checked at configure time, so this script only builds.

foreach(required TINYASR_DIR TINYASR_CARGO TINYASR_RUST_VERSION TINYASR_RUST_TARGET TINYASR_TARGET_DIR TINYASR_OUTPUT TINYASR_LINKER TINYASR_WORKING_DIR)
    if(NOT DEFINED ${required} OR "${${required}}" STREQUAL "")
        message(FATAL_ERROR "TinyASR build: ${required} is not set")
    endif()
endforeach()

set(ENV{RUSTUP_AUTO_INSTALL} "0")

string(TOUPPER "${TINYASR_RUST_TARGET}" target_upper)
string(REPLACE "-" "_" target_env "${target_upper}")
set(ENV{CARGO_TARGET_${target_env}_LINKER} "${TINYASR_LINKER}")
if(DEFINED TINYASR_AR AND NOT "${TINYASR_AR}" STREQUAL "")
    set(ENV{AR_${TINYASR_RUST_TARGET}} "${TINYASR_AR}")
endif()

set(tinyasr_command
        "${TINYASR_CARGO}" "+${TINYASR_RUST_VERSION}" rustc
        --lib
        --release
        --offline
        --features c-api
        --crate-type staticlib
        --target "${TINYASR_RUST_TARGET}"
        --target-dir "${TINYASR_TARGET_DIR}"
        --manifest-path "${TINYASR_DIR}/Cargo.toml")
if(DEFINED TINYASR_RUSTFLAGS AND NOT "${TINYASR_RUSTFLAGS}" STREQUAL "")
    separate_arguments(rustflags NATIVE_COMMAND "${TINYASR_RUSTFLAGS}")
    list(APPEND tinyasr_command -- ${rustflags})
endif()

execute_process(
        COMMAND ${tinyasr_command}
        WORKING_DIRECTORY "${TINYASR_WORKING_DIR}"
        RESULT_VARIABLE build_result
        OUTPUT_VARIABLE build_out
        ERROR_VARIABLE build_err)

if(NOT build_result EQUAL 0)
    message(FATAL_ERROR
            "TinyASR (${TINYASR_RUST_TARGET}) failed to build with Rust ${TINYASR_RUST_VERSION}.\n"
            "${build_out}\n${build_err}\n"
            "Install the target with "
            "`rustup target add --toolchain ${TINYASR_RUST_VERSION} ${TINYASR_RUST_TARGET}`.")
endif()

if(NOT EXISTS "${TINYASR_OUTPUT}")
    message(FATAL_ERROR "TinyASR build finished but ${TINYASR_OUTPUT} is missing")
endif()

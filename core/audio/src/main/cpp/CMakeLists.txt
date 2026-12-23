cmake_minimum_required(VERSION 3.22.1)
project(bluecom_audio C)

set(THIRD_PARTY ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party)

set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

add_subdirectory(${THIRD_PARTY}/opus opus EXCLUDE_FROM_ALL)

add_library(bluecom_opus SHARED opus_jni.c)
target_link_libraries(bluecom_opus PRIVATE opus)

# RNNoise shares function names with Opus (kiss_fft, celt_lpc, pitch...), so it lives in its own
# shared library with hidden symbols instead of being linked next to Opus.
add_library(rnnoise STATIC
    ${THIRD_PARTY}/rnnoise/src/denoise.c
    ${THIRD_PARTY}/rnnoise/src/rnn.c
    ${THIRD_PARTY}/rnnoise/src/pitch.c
    ${THIRD_PARTY}/rnnoise/src/kiss_fft.c
    ${THIRD_PARTY}/rnnoise/src/celt_lpc.c
    ${THIRD_PARTY}/rnnoise/src/nnet.c
    ${THIRD_PARTY}/rnnoise/src/nnet_default.c
    ${THIRD_PARTY}/rnnoise/src/parse_lpcnet_weights.c
    ${THIRD_PARTY}/rnnoise/src/rnnoise_data.c
    ${THIRD_PARTY}/rnnoise/src/rnnoise_tables.c
)
target_include_directories(rnnoise PUBLIC ${THIRD_PARTY}/rnnoise/include PRIVATE ${THIRD_PARTY}/rnnoise/src)
target_compile_options(rnnoise PRIVATE -O2 -w -fvisibility=hidden)

add_library(bluecom_denoise SHARED denoise_jni.c)
target_link_libraries(bluecom_denoise PRIVATE rnnoise m)
target_link_options(bluecom_denoise PRIVATE -Wl,--exclude-libs,ALL)
target_link_options(bluecom_opus PRIVATE -Wl,--exclude-libs,ALL)

# Opus and RNNoise are unusably slow without optimisation, so debug builds compile them optimised too.
target_compile_options(opus PRIVATE -O2 -w)
target_compile_options(bluecom_opus PRIVATE -O2 -Wall)
target_compile_options(bluecom_denoise PRIVATE -O2 -Wall)

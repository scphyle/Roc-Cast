# JNI glue for roc-toolkit, from roc-java v0.2.1 (roc_jni/), trimmed to Android.
cmake_minimum_required(VERSION 3.22.1)

project(RocJni C)

if(NOT DEFINED ROC_BASE_DIR)
    message(FATAL_ERROR "ROC_BASE_DIR not set (run roc/build-libroc.sh)")
endif()

set(ROC_LIB ${ROC_BASE_DIR}/lib/${ANDROID_ABI}/libroc.so)
if(NOT EXISTS ${ROC_LIB})
    message(FATAL_ERROR "${ROC_LIB} missing: run roc/build-libroc.sh ${ANDROID_ABI}")
endif()

add_library(roc_jni SHARED
        impl/channel_set.c
        impl/clock_source.c
        impl/common.c
        impl/context.c
        impl/endpoint.c
        impl/fec_encoding.c
        impl/frame_encoding.c
        impl/logger.c
        impl/packet_encoding.c
        impl/protocol.c
        impl/receiver.c
        impl/resampler_backend.c
        impl/resampler_profile.c
        impl/sender.c
        )

target_compile_options(roc_jni PRIVATE
        -Wall
        -Wextra
        -Wno-system-headers
        -Wno-unused-parameter
        )

target_include_directories(roc_jni
        PRIVATE impl/
        PUBLIC export/
        )
target_include_directories(roc_jni SYSTEM PRIVATE ${ROC_BASE_DIR}/include/${ANDROID_ABI})

add_library(lib_roc SHARED IMPORTED)
set_target_properties(lib_roc PROPERTIES IMPORTED_LOCATION ${ROC_LIB})
target_link_libraries(roc_jni lib_roc)

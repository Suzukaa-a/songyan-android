cmake_minimum_required(VERSION 3.22.1)
project(songyan_voice LANGUAGES CXX)

add_library(songyan_voice SHARED
    voice_jni.cc
    speech/sylm_engine.cc
    speech/mobile_aed.cc
    speech/mobile_audio.cc
    speech/mobile_dictation.cc
    speech/mobile_transcription.cc
    editor/syasr_engine.cc
)
target_compile_features(songyan_voice PRIVATE cxx_std_20)
target_compile_definitions(songyan_voice PRIVATE SONGYAN_QUANT_KERNELS_ONLY)
target_include_directories(songyan_voice PRIVATE speech editor)
target_compile_options(songyan_voice PRIVATE
    -O3 -fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections
)
target_link_options(songyan_voice PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map
)
set_property(TARGET songyan_voice APPEND PROPERTY LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/exports.map")

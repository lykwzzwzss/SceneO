cmake_minimum_required(VERSION 3.4.1)

add_library(
        native-lib
        SHARED
        native-lib.cpp)

add_executable(
        scene_sampler
        scene_sampler.c)

set_target_properties(
        scene_sampler
        PROPERTIES
        OUTPUT_NAME "scene_sampler"
        PREFIX "lib"
        SUFFIX ".so")

find_library(
        log-lib
        log)

target_link_libraries(
        native-lib
        ${log-lib})

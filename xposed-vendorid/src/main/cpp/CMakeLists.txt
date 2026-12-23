cmake_minimum_required(VERSION 3.22.1)
project(airpods_vendorid LANGUAGES CXX)

add_library(airpods_vendorid SHARED vendorid_hook.cpp)

target_compile_options(airpods_vendorid PRIVATE
    -Wall
    -Wextra
    -Werror
    -fno-exceptions
    -fno-rtti
)

target_link_options(airpods_vendorid PRIVATE
    -Wl,-z,max-page-size=16384
)

target_link_libraries(airpods_vendorid
    log
    dl
)

cmake_minimum_required(VERSION 3.22.1)
project(skynet_ssl_hook LANGUAGES CXX)

add_library(skynet_ssl_hook SHARED
    skynet_ssl_hook.cpp
)

set_target_properties(skynet_ssl_hook PROPERTIES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED ON
    CXX_VISIBILITY_PRESET hidden
)

target_compile_options(skynet_ssl_hook PRIVATE
    -O2
    -Wall
    -Wextra
    -Wno-unused-parameter
)

find_library(log-lib log)

target_link_libraries(skynet_ssl_hook
    ${log-lib}
    dl
)

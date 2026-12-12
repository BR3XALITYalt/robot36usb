cmake_minimum_required(VERSION 3.22.1)

project(robot36usb)

add_library(robot36usb SHARED
    usb_iso_capture.cpp
)

target_compile_features(robot36usb PRIVATE cxx_std_17)
target_compile_options(robot36usb PRIVATE -Wall -Wextra -Werror=return-type)
target_link_libraries(robot36usb log)

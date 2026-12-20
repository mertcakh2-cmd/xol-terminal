cmake_minimum_required(VERSION 3.22.1)
project(xolpty C CXX)

add_library(xolpty SHARED pty.c jni.cpp)
target_compile_options(xolpty PRIVATE -Wall -Wextra -O2)

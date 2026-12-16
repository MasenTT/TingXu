#!/bin/bash
set -eu
cd "$(dirname "$0")"
mkdir -p build
clang++ -std=c++17 -O2 -Wall -Wextra -Ivendor/include engine/inference.cpp engine/cli.cpp -Lvendor/mac -lsherpa-onnx-c-api -Wl,-rpath,@executable_path/../vendor/mac -o build/tingxu

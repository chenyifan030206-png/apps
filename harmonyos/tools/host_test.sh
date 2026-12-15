#!/usr/bin/env bash
# Run from any directory with a C++17 toolchain, Pillow, Ninja, CMake, Node 24 and the node_api.h headers.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${QY_NODE_HEADERS:?Set QY_NODE_HEADERS to the directory containing node_api.h}"
python3 harmonyos/tools/fetch_deps.py
python3 harmonyos/tools/check.py
cmake -S harmonyos/entry/src/main/cpp -B harmonyos/build/host -G Ninja \
  -DQY_HOST_TEST=ON -DQY_NODE_HEADERS="$QY_NODE_HEADERS" -DCMAKE_BUILD_TYPE=Release
cmake --build harmonyos/build/host --target qy_test qy_host_node --parallel 4
out="$(mktemp -d harmonyos/build/check-XXXXXX)"
harmonyos/build/host/qy_test "$out" "$@"
node --test harmonyos/tests/bridge.test.mjs
echo "Host fixture output: $out"

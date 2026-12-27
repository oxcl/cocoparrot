#!/bin/sh
# Puts what runs the voice model in the browser beside the page's own files; wrangler does it before each start and deploy.
set -e
cd "$(dirname "$0")/.."
from=$(node -p 'require("path").dirname(require.resolve("onnxruntime-web/package.json"))' 2>/dev/null || echo ../../node_modules/onnxruntime-web)/dist
mkdir -p public/runtime
cp "$from/ort.wasm.min.mjs" "$from/ort-wasm-simd-threaded.mjs" "$from/ort-wasm-simd-threaded.wasm" public/runtime/

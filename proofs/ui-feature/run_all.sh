#!/bin/sh
# Runs every proof script with the Python that has z3-solver (default: python3).
PY=${PY:-python3}
cd "$(dirname "$0")" || exit 1
for f in zoom.py planner.py intmath.py logadd.py jobvm_model.py reader_model.py ocr_model.py; do
  echo "=== $f"; "$PY" "$f" || exit 1
done

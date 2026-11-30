# Proofs

Z3 scripts that check arithmetic invariants of the Kotlin code, and plain-Python explicit-state models (`remote_ordering.py`) of the engine process protocol. Each script models a few
Kotlin lines (quoted with file:line in the script), asserts the negation of an invariant
under the preconditions the code establishes, and prints `PROVED` (unsat) or a model
(sat, a counterexample). A proof holds only if the quoted lines were transcribed correctly,
so review the transcription. The inventory that explains each entry is
`docs/invariants/engine-core.md`.

Set up once (Python 3.10+, network access to PyPI):

```
python3 -m venv /tmp/proofs-venv && /tmp/proofs-venv/bin/pip install z3-solver
```

To run every script (from the repository root, about 1 minute):

```
for f in proofs/*/*.py; do /tmp/proofs-venv/bin/python -I -u "$f" || echo "FAILED: $f"; done
```

The JUnit side (exhaustive and randomized tests of the real code, and the counterexamples) is
`./gradlew testDebugUnitTest --tests 'app.venkat.offkit.invariants.engine.*'`.

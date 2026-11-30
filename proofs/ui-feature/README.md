# Proofs: UI and feature invariants (I2)

Scripts for the entries of `docs/invariants/ui-feature.md`.

Install Z3 into a virtualenv (any directory; nothing is added to the Gradle build):

    python3 -m venv /path/to/i2-venv
    /path/to/i2-venv/bin/pip install z3-solver      # tested with the version reporting 5.4.1

Run them all (about 1.5 minutes):

    PY=/path/to/i2-venv/bin/python proofs/ui-feature/run_all.sh

Each SMT query asserts the preconditions the code establishes plus the NEGATION of the invariant.
`PROVED` = unsat. `COUNTEREXAMPLE` = sat, with the model printed. `WITNESS (expected)` = a
satisfiable query that shows a precondition is needed (what goes wrong outside the domain).
`jobvm_model.py` is plain Python (no Z3): an explicit-state BFS that prints the number of states.

Files:
- `kt.py`: Kotlin semantics helpers (`coerceIn` that throws when min > max, wrap-around BitVecs).
- `zoom.py`: I2-01, I2-02, I2-03. `planner.py`: I2-04, I2-06, I2-08.
- `intmath.py`: I2-09, I2-10, I2-11, I2-13, I2-20, I2-21. `logadd.py`: I2-12.
- `ocr_model.py`: I2-26 (tied by `OcrRunInvariantsTest.kt`).
- `reader_model.py`: I2-27 (tied by `ReaderLifecycleInvariantsTest.kt`).
- `jobvm_model.py`: I2-22, I2-23 (tied to the real code by
  `app/src/test/java/app/venkat/offkit/invariants/ui/JobViewModelInvariantsTest.kt`).

Every script quotes the Kotlin it models with file:line (at `overhaul` 6dd5126). A proof is only as
good as that transcription: re-check it when the quoted lines change.

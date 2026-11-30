import sys, functools
print = functools.partial(print, flush=True)
"""Shared helpers: Kotlin semantics in Z3 and a uniform verdict printer.

Int = 32-bit two's complement BitVec (wraps), Long = 64-bit; `/` truncates (bvsdiv),
`%` is the truncating remainder (bvsrem). Float/Double = IEEE binary32/binary64 (Z3 FP
theory: NaN, +-0, infinities, subnormals), arithmetic rounds to nearest-even like the JVM.
"""
from z3 import (BitVec, BitVecVal, FP, FPSort, Float32, Float64, RNE, RTP, Solver, sat, unsat,
                fpIsNaN, fpLEQ, fpGEQ, fpLT, fpGT, fpEQ, fpIsInf, If, And, Or, Not)

F32 = Float32()
F64 = Float64()


def coerce_in_f(x, lo, hi):
    """Float.coerceIn(lo, hi) (kotlin.ranges, _Ranges.kt): throws IAE if lo > hi, else
    `if (this < lo) lo else if (this > hi) hi else this` (NaN passes through).
    Returns (value, throws)."""
    throws = fpGT(lo, hi)
    return If(fpLT(x, lo), lo, If(fpGT(x, hi), hi, x)), throws


def coerce_in_bv(x, lo, hi):
    """Int/Long.coerceIn: throws IAE if lo > hi (signed)."""
    return If(x < lo, lo, If(x > hi, hi, x)), lo > hi


def check(name, solver, expect="unsat"):
    """`solver` holds preconditions + NEGATION of the invariant.
    unsat -> PROVED; sat -> the model is a counterexample (or, with expect='sat', a witness)."""
    r = solver.check()
    if r == unsat:
        print(f"{name}: PROVED" + ("" if expect == "unsat" else "  (UNEXPECTED: no witness)"))
        return True
    if r == sat:
        tag = "COUNTEREXAMPLE" if expect == "unsat" else "WITNESS (expected)"
        print(f"{name}: {tag}")
        m = solver.model()
        for d in sorted(m.decls(), key=lambda d: d.name()):
            print(f"    {d.name()} = {m[d]}")
        return False
    print(f"{name}: UNKNOWN ({solver.reason_unknown()})")
    return False

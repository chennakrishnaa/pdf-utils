"""I2-12: CtcForward.logAdd never yields NaN, is >= max(x, y) and is finite for finite inputs.

Transcribed Kotlin (feature/ocr/CtcForward.kt:41-46); the proof is only as good as this:
    fun logAdd(x: Double, y: Double): Double {
        if (x == Double.NEGATIVE_INFINITY) return y
        if (y == Double.NEGATIVE_INFINITY) return x
        val m = max(x, y)
        return m + ln1p(exp(-(kotlin.math.abs(x - y))))
    }
Z3 has no exp/ln1p, so they are abstracted by what java.lang.Math guarantees (results within
1 ulp, semi-monotonic, exp(-inf) = 0, exp(NaN) = NaN, ln1p(0) = 0, ln1p(NaN) = NaN):
    exp(-d) for d >= 0 (d may be +inf)      -> some e in [0, 1]       (NaN iff d is NaN)
    ln1p(e) for e in [0, 1]                 -> some l in [0, 0.7]     (ln 2 = 0.6931...; 1 ulp slack)
kotlin.math.max(Double, Double) = Math.max (NaN if either is NaN).
Precondition: x, y are not NaN and not +inf (log probabilities: finite or -inf). Where the
emissions come from (engine CtcEvidence.logProb) is outside this area: see the doc, I2-12.
"""
from z3 import *
from kt import F64, check

x, y, e, l = FP("x", F64), FP("y", F64), FP("e", F64), FP("l", F64)
NINF = fpMinusInfinity(F64)
PINF = fpPlusInfinity(F64)
zero, one = FPVal(0.0, F64), FPVal(1.0, F64)


def log_add(x, y, assume):
    d = fpAbs(fpSub(RNE(), x, y))
    assume.append(If(fpIsNaN(d), fpIsNaN(e), And(fpGEQ(e, zero), fpLEQ(e, one))))  # e = exp(-d)
    assume.append(If(fpIsNaN(e), fpIsNaN(l), And(fpGEQ(l, zero), fpLEQ(l, FPVal(0.7, F64)))))  # l = ln1p(e)
    m = If(Or(fpIsNaN(x), fpIsNaN(y)), fpNaN(F64), If(fpGEQ(x, y), x, y))
    return If(fpEQ(x, NINF), y, If(fpEQ(y, NINF), x, fpAdd(RNE(), m, l)))


pre = [Not(fpIsNaN(x)), Not(fpIsNaN(y)), Not(fpEQ(x, PINF)), Not(fpEQ(y, PINF))]

A = []
r = log_add(x, y, A)
s = Solver()
s.add(*pre, *A)
s.add(Or(fpIsNaN(r), fpLT(r, x), fpLT(r, y)))
check("I2-12a logAdd(x, y) is not NaN and >= max(x, y) (x, y not NaN, not +inf)", s)

A = []
r = log_add(x, y, A)
s = Solver()
s.add(*pre, *A, Not(fpIsInf(x)), Not(fpIsInf(y)), fpIsInf(r))
check("I2-12b logAdd of finite values is finite (m + l never rounds to +inf)", s)

A = []
r = log_add(x, y, A)
s = Solver()
s.add(*A, fpEQ(x, PINF), fpEQ(y, PINF), fpIsNaN(r))
check("I2-12c witness: two +inf inputs give NaN (why the precondition matters)", s, expect="sat")

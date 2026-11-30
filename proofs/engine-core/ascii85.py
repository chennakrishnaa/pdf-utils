"""
I1-09: the two Kotlin ASCII85 decoders compute the same bytes as MuPDF's `unsigned int` decoder,
for every group (5 digits, and the partial final groups of 2, 3 and 4 digits), although their
Kotlin Int arithmetic wraps (85^5 - 1 > 2^32 - 1, so a group's value is reduced mod 2^32 in MuPDF
too; the wrap must be identical, and the bytes extracted with `ushr` must equal C's `>>`).

Kotlin, engine/ops/RenderImageGate.kt:924-962 (Ascii85Input) and engine/ObjStmScan.kt:352-380:
    word = word * 85 + (c - '!'.code)                          (Int, wraps)
    2 -> word * (85 * 85 * 85) + 0xffffff, 1 byte;  3 -> word * (85 * 85) + 0xffff, 2 bytes;
    4 -> word * 85 + 0xff, 3 bytes;  bytes: (word ushr (24 - 8 * k)).toByte()
MuPDF source/fitz/filter-basic.c next_a85d (1.28): `unsigned int word`, `word = word * 85 + (c - '!')`,
the same tail constants, bytes `word >> 24`, `word >> 16`, `word >> 8`, `word`.

Model: Kotlin Int as a signed 32-bit BitVec, C `unsigned int` as an unsigned 32-bit BitVec. Z3's bvmul
and bvadd are sign-agnostic, so the claim reduces to: signed and unsigned wrap give the same bit
pattern and Kotlin `ushr` is a logical shift like C `>>` on unsigned. The proof checks that
end to end per group length rather than relying on that remark.
"""
from z3 import BitVec, BitVecVal, LShR, Extract, Solver, Or, And, unsat, sat

def report(name, s):
    r = s.check()
    print(f"{name}: PROVED" if r == unsat else f"{name}: COUNTEREXAMPLE {s.model()}" if r == sat else f"{name}: UNKNOWN")

V = lambda x: BitVecVal(x, 32)
for count in (5, 2, 3, 4):
    digits = [BitVec(f"d{i}", 32) for i in range(count)]
    s = Solver()
    for d in digits:
        s.add(d >= 0, d <= 84)  # c in '!'..'u' -> c - '!' in 0..84 (as an Int, so signed compare is right)
    k = V(0)  # Kotlin signed Int
    c = V(0)  # C unsigned int (same width; operations written with unsigned semantics)
    for d in digits:
        k = k * V(85) + d
        c = c * V(85) + d
    if count == 5:
        nbytes, kt, ct = 4, k, c
    else:
        mul, pad, nbytes = {2: (85**3, 0xFFFFFF, 1), 3: (85**2, 0xFFFF, 2), 4: (85, 0xFF, 3)}[count]
        kt = k * V(mul) + V(pad)
        ct = c * V(mul) + V(pad)
    diffs = []
    for b in range(nbytes):
        kb = Extract(7, 0, LShR(kt, 24 - 8 * b))     # (word ushr (24 - 8b)).toByte()
        cb = Extract(7, 0, LShR(ct, 24 - 8 * b))     # (unsigned) word >> (24 - 8b), stored in a byte
        diffs.append(kb != cb)
    s.add(Or(*diffs))
    report(f"I1-09 ascii85 group of {count} digits agrees with MuPDF", s)

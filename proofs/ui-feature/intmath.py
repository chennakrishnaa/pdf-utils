"""I2-09, I2-10, I2-11, I2-13, I2-20, I2-21: Int/Long facts (BitVec with wrap-around).

Transcribed Kotlin; the proof is only as good as this transcription:

  ui/components/Format.kt:73-75
      fun savingPercent(originalBytes: Long, newBytes: Long): Int {
          if (originalBytes <= 0 || newBytes >= originalBytes) return 0
          return ((originalBytes - newBytes) * 100 / originalBytes).toInt().coerceIn(1, 100) }
  feature/reader/ReaderSearch.kt (SearchMath.step)
      size <= 0 -> -1; current !in 0 until size -> if (forward) 0 else size - 1
      forward -> (current + 1) % size; else -> (current - 1 + size) % size
  feature/ocr/CtcForward.kt:22-37
      val n = 2 * text.length + 1; fun label(s) = if (s % 2 == 0) null else text[s / 2]
      if (s >= 2 && s % 2 == 1 && text[s / 2] != text[s / 2 - 1]) v = logAdd(v, a[s - 2])
      return if (n > 1) logAdd(a[n - 1], a[n - 2]) else a[0]
  feature/reader/ReaderSelection.kt:188-193 boundedHighlights
      if (rects.size <= max) return rects; val run = (rects.size + max - 1) / max
      return rects.chunked(run) { ... }       (chunked: require(size > 0); ceil(size / run) chunks)
  feature/reader/ReaderSearch.kt scanPages / find
      val limit = SearchMath.MAX_HITS - results.hits.size   ... find returns <= limit hits
      (while (i < n && out.size < limit)) ... if (results.hits.size >= MAX_HITS) { capped = true; break }
  feature/ocr/OcrViewModel.kt:290,377-394
      var total = 0L; val room = ExtractLimits.MAX_TOTAL_CHARS - total
      if (whole.length > room || text.length > room) { keptFull = capText(whole, room.toInt());
          kept = capText(text, room.toInt()); ... return }        (capText(s, m).length <= m for m >= 0)
      total += whole.length
"""
from z3 import *
from kt import coerce_in_bv, check

# ---------- I2-09 savingPercent ----------
o, n = BitVecs("originalBytes newBytes", 64)
BOUND = BitVecVal(1 << 56, 64)                  # A6: files under 64 PiB
# Two facts make the 64-bit result the true percent: the product does not wrap, and the
# quotient (o-n)*100/o lies in [0, 100] (so toInt() is exact and coerceIn only lifts 0 to 1).
# The second is linear: 0 <= (o-n)*100 < 101*o given 0 < o-n <= o.
prod = (o - n) * 100
s = Solver(); s.add(o > 0, n >= 0, n < o, o <= BOUND)
s.add(Or(Not(BVMulNoOverflow(o - n, BitVecVal(100, 64), True)), prod < 0, prod >= o * 101))
check("I2-09 savingPercent: (orig-new)*100 never wraps and the quotient is in [0,100], for 0 <= new < orig <= 2^56", s)
s = Solver(); s.add(o > 0, n >= 0, n < o, Not(BVMulNoOverflow(o - n, BitVecVal(100, 64), True)))
check("I2-09b witness: without the size bound the Long product overflows", s, expect="sat")

# ---------- I2-10 SearchMath.step ----------
size, cur = BitVecs("size current", 32)
for fwd in (True, False):
    inr = And(cur >= 0, cur < size)
    r = If(Not(inr), BitVecVal(0, 32) if fwd else size - 1,
           SRem(cur + 1, size) if fwd else SRem(cur - 1 + size, size))
    s = Solver(); s.add(size > 0, size <= (1 << 30), Or(r < 0, r >= size))   # callers: size <= MAX_HITS (I2-20)
    check(f"I2-10 step(0 < size <= 2^30, any current, forward={fwd}) in [0, size)", s)
s = Solver(); s.add(size > 0, cur >= 0, cur < size, SRem(cur - 1 + size, size) < 0)
check("I2-10b witness: for size > 2^30 the backward step wraps (function contract only; unreachable)", s, expect="sat")

# ---------- I2-11 CtcForward indices ----------
L, st = BitVecs("textLength sIndex", 32)
nn = 2 * L + 1
pre = [L >= 0, L < (1 << 30) - 1]               # A7: words shorter than 2^30 - 1 chars
s = Solver(); s.add(*pre, st >= 0, st < nn)
odd = SRem(st, 2) == 1
bad = Or(nn <= 0,
         And(odd, Or(st / 2 < 0, st / 2 >= L)),                               # text[s / 2]
         And(st >= 2, odd, Or(st / 2 - 1 < 0, st / 2 - 1 >= L, st - 2 < 0)),  # text[s/2-1], a[s-2]
         And(st >= 1, Or(st - 1 < 0, st - 1 >= nn)),                          # a[s - 1]
         And(nn > 1, nn - 2 < 0))                                             # a[n - 2]
s.add(bad)
check("I2-11 CtcForward: n > 0 and every index (text[s/2], text[s/2-1], a[s-1], a[s-2], a[n-2]) in range", s)
s = Solver(); s.add(L >= 0, nn <= 0)
check("I2-11b witness: n = 2*len+1 overflows for len >= 2^30", s, expect="sat")

# ---------- I2-13 boundedHighlights ----------
sz = BitVec("rectsSize", 32); mx = BitVecVal(500, 32)    # the only caller uses the default 500
run = (sz + mx - 1) / mx
# chunked(run) makes ceil(size/run) chunks; ceil(size/run) <= 500  <=>  size <= 500*run (run > 0).
s = Solver(); s.add(sz > mx, sz <= 0x7FFFFFFF - 499)
s.add(Or(run <= 0, ZeroExt(32, sz) > ZeroExt(32, run) * 500))
check("I2-13 boundedHighlights: run > 0 and at most 500 rectangles, for size <= Int.MAX - 499", s)
s = Solver(); s.add(sz > mx, run <= 0)
check("I2-13b witness: size + 499 overflows (chunked would throw)", s, expect="sat")

# ---------- I2-20 search hit cap (inductive step over one page) ----------
MAXH = 10_000
hb, found = BitVecs("hitsBefore found", 32)
lim = BitVecVal(MAXH, 32) - hb
s = Solver()
s.add(hb >= 0, hb < MAXH)                        # induction hyp.: a page starts only below the cap
s.add(found >= 0, found <= lim)                  # find(): out.size < limit guards each add
after = hb + found
s.add(Or(lim <= 0, after > MAXH, after < 0, And(after < MAXH, Not(after < MAXH))))
check("I2-20 hits.size <= MAX_HITS after every page; limit > 0 at every page start", s)

# ---------- I2-21 OCR total-characters cap ----------
MAXC = 5_000_000
tot, ttot = BitVecs("totalFull totalFiltered", 64)
wl, tl = BitVecs("wholeLen textLen", 32)
W, T = SignExt(32, wl), SignExt(32, tl)
room = BitVecVal(MAXC, 64) - tot
def step_ok(assume_full_ge_filtered):
    s = Solver()
    s.add(tot >= 0, tot <= MAXC, ttot >= 0, ttot <= tot)    # induction hypothesis
    s.add(wl >= 0, tl >= 0)
    if assume_full_ge_filtered: s.add(tl <= wl)             # A8: full variant never shorter
    cut = Or(W > room, T > room)
    roomInt = Extract(31, 0, room)
    # cut branch: capText(.., room.toInt()) keeps <= room chars; the run ends.
    k, kf = BitVecs("keptLen keptFullLen", 32)
    cut_bad = Or(SignExt(32, roomInt) != room,              # room.toInt() exact
                 And(k >= 0, k <= roomInt, kf >= 0, kf <= roomInt,
                     Or(tot + SignExt(32, kf) > MAXC, ttot + SignExt(32, k) > MAXC)))
    ok_bad = Or(tot + W > MAXC, ttot + T > tot + W)
    s.add(If(cut, cut_bad, ok_bad))
    return s
check("I2-21 OCR: both variants stay <= MAX_TOTAL_CHARS and room.toInt() is exact (given full >= filtered)", step_ok(True))
check("I2-21b witness: without 'full >= filtered' the filtered total can pass the cap", step_ok(False), expect="sat")

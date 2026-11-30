# X1: ObjStmScan byte scan

Scope: `app/src/main/java/app/venkat/offkit/engine/ObjStmScan.kt` only. The verdicts, refusal
reasons, limits, check order and review-finding comments are unchanged. Memory use is unchanged:
the scan still reads through fixed 64 KiB positional windows plus the 48-byte `refBefore` buffer,
and it never reads the whole file.

## Where the time went (before)

Measured by sampling the scanning thread's stack every 0.2 ms while `check` ran in a loop. The
samples land at safepoints, so the shares are approximate.

| Input | Share | Where |
|---|---|---|
| photo PDF, 67 MB | ~95% | `nextObj`: `Window.at(p)` for every byte (range checks, window test, `ByteBuffer.get`) |
| | ~3% | `pread` (64 KiB window refills) |
| | ~2% | `objAt` on each `o`/`#` (about 1 byte in 128 of random data) |
| 500-page book, 0.1 MB | ~25% | `nextObj`, per byte as above |
| | ~20% | `pread`: `refBefore` did one 48-byte positional read per `obj` keyword |
| | ~25% | `decode`: inflating the 10 object streams, `Inflater` init, `ByteBuffer.wrap` per read |
| | ~15% | tokenising dictionaries (`lexName`, `String.hashCode` in the `when` on `word.toString()`) |

## What changed

1. `nextObj` no longer calls `Window.at` for every byte. Once `at(p)` has loaded the window,
   `skipInWindow` scans the window's backing array directly.
2. `skipInWindow` reads 8 bytes at a time (`ByteBuffer.getLong`, little-endian). The mask
   `zeroBytes(v xor 0x6f..) or zeroBytes(v xor 0x23..)` is exact for each byte, with no carries
   between bytes, so it marks exactly the bytes that are `o` or `#`. Each marked byte is checked
   in order. The scan skips an `o` whose next byte is neither `b` nor `#`, and a `#` whose next
   byte is not `6`, because `objAt` returns -1 for both (`#6f`/`#6F` is the only escaped `o`). Any
   other `o`/`#` goes through the unchanged `objAt` + before/after checks, and so does an `o`/`#`
   that is the window's last byte. The window ends are handled as before: `at(p)` refills, and
   returns -1 at the end of the file.
3. `refBefore` now reads the bytes in front of `obj` from the search window when the window holds
   all of `[o-48, o)`, which is the usual case. Otherwise it does the same positional read as
   before.

## Differential check (identical behaviour)

I wrote a throwaway test (not committed) that builds a deterministic corpus of **39,300 inputs**
and records each verdict as a line: accepted with the recorded refs, `overflow` and `rawTotal`;
refused with its `PdfError`; any other exception; or, for some entries, the `lexToken` output. The
corpus:
- 5,000 cases from `ObjStmScanPropertyTest`'s generator. Each case is run as built, with random
  small `maxStream`/`maxTotal` limits, truncated at a random length, mutated (byte changes,
  deletions, token insertions), and mutated plus truncated with random limits;
- 6,000 "token soup" files (random binary or digit/space noise with `obj`, `o#62j`, `#6f#62#6a`,
  `stream`, `endstream`, `<<`, `/N`, `/Filter`, ... sprinkled in). 300 of them are 64-316 KiB,
  with tokens placed across 64 KiB window boundaries;
- 2,000 pure random binary files, up to 200 KB;
- 600 property cases split or offset by about 64 KiB of random filler, so headers, `refBefore`
  context and dictionaries straddle window boundaries;
- 2,500 `lexToken` probes at random offsets.

I recorded the verdicts on the original code (474ab91) first, then on e882e01 and on the final
code. Diff result: **0 differences**, byte-identical output, in both cases.

Test gate: `ObjStm*`, `EngineSecurityTest`, `PdfReaderTest` and `properties.engine.*` ran 105
tests: 0 failures, 0 errors. Two were skipped: NC-1 (`@Ignore`, unchanged) and the throwaway
corpus test, which only runs when given an output path.

## Before / after

`OFFKIT_BENCH=1 ... --tests app.venkat.offkit.perf.PdfBench`, run alternately after / before /
after / before in one session. The 8-core machine was shared, with a load average of 10-17.

| Case | Before median | Before min | After median | After min | Speedup (median) |
|---|---|---|---|---|---|
| photo PDF 67.1 MB, round 1 | 551.65 ms | 507.93 ms | 47.52 ms | 40.28 ms | 11.6x |
| photo PDF 67.1 MB, round 2 | 568.62 ms | 526.80 ms | 36.22 ms | 33.69 ms | 15.7x |
| 500-page book 0.1 MB, round 1 | 2.16 ms | 2.09 ms | 656.81 us | 584.29 us | 3.3x |
| 500-page book 0.1 MB, round 2 | 2.46 ms | 2.41 ms | 580.44 us | 497.79 us | 4.2x |

Photo PDF: 11.6x-15.7x (about 1.4-1.9 GB/s, up from about 120 MB/s). Book: 3.3x-4.2x.
`PdfInputs.open` was not re-measured separately in this session.

## What bounds it now

- Photo PDF, measured in isolation in the same JVM:
  - reading 67 MB through 64 KiB positional reads alone: 11-16 ms;
  - SWAR search alone over in-memory data: about 20 ms;
  - observed total: 34-47 ms.

  The search loop is bound by arithmetic, at about 10 ALU operations per 8 bytes. C2 does not
  vectorise a loop with an early exit, and a branch-free reduction loop with no exit ran at
  memory-copy speed.
- Book: about half of what remains is inflating the 10 object streams (`Inflater`, native). The
  rest is per-object tokenising (`lexName`, `word.toString()` plus `String.hashCode` in the
  `when`) and `decode`'s 64 KiB read and `ByteBuffer.wrap` per candidate. I did not change these.

## Tried, did not help (microbenchmarks on 64 MB of random data in one JVM; the search alone, not counting the 7 ms copy)

| Variant | Time | Result |
|---|---|---|
| plain byte loop over the array (`x == 'o' \|\| x == '#'`) | ~45 ms | kept as step 1, then replaced |
| 256-entry boolean table | ~38 ms | slower than SWAR |
| SWAR with the classic `(x-0x01..) & ~x & 0x80..` pre-test, exact mask only on a hit | ~20 ms | same as the exact mask |
| SWAR on 16 bytes (two longs) per iteration | | no gain |
| "pair" mask: `o` followed by `b`/`#`, or `#` followed by `6`, using a second unaligned `getLong(i+1)` or shifts | ~30 ms | slower: more arithmetic per byte |
| OR of pair masks over 32-1024-byte groups before the exact scan | ~35-40 ms | slower |
| 1 MiB windows instead of 64 KiB, or direct buffers | | within noise for the raw read cost |

`VarHandle` byte-array views are not used, because they need Android API 33 (minSdk is 26).
`ByteBuffer.getLong` on the heap window works at every API level. Its speed on ART has not been
measured here.

# X4: Enhanced OCR recognition batching

Task: reduce Enhanced OCR time per page where our code controls it (how `PaddlePipeline.recognizeBoxes`
feeds the recognition model, ORT session options), without changing the recognised text, the reading
order, the doubtful marks or the corrections.

**Result: no change met the bar, and nothing in the pipeline was changed. Measured speedup: 1.0x.**
The best candidate (batches of 12 instead of 6) measured 1.12x on the recognition step of twocol
(median 4580 to 4102 ms). It changed the text of one line in the 567-line check, so it was not
committed. It is listed as a proposal below.

Committed: a KDoc note on `recognizeBoxes` saying why the batch plan is a results decision, and a
gated bench case `PaddleBench.recognitionCostByBatchShape` that measures rec cost by batch shape and
the padding per page.

Host: x86-64, 8 cores, shared with other workers. Load average was 6.5 to 9 during the runs, so
single numbers are noisy. Desktop ONNX Runtime, 4 intra-op threads (`OrtPaddleModels.defaultThreads`).

## Step 1: measurements

### Crop widths and padding (fixture pages, current plan)

The crops are **already sorted by width** before batching (`order = boxes.indices.sortedBy { widths[it] }`),
so candidate (a), width-bucketed batches with the original order restored, is the code as it stands.
The batches are runs of 6 neighbours in width order. The only padding is inside each run and from
the 320-column minimum.

| page | crops | widths | real columns | columns fed | padding | rec calls |
|---|---|---|---|---|---|---|
| paras-300 | 21 | 186..1594 | 28,198 | 31,176 | 9.6% | 4 |
| twocol-300 | 124 | 226..1030 | 106,196 | 107,998 | 1.7% | 21 |
| symbols-300 | 44 | 730..1442 | 47,350 | 48,580 | 2.5% | 8 |

Almost all of the waste is in the first (narrowest) batch of a page:

- paras batch 1 is `[186, 467, 1100, 1359, 1362, 1373]`, padded to 1373: 29% waste.
- twocol batch 1 is `[226, 318, 597, 621, 663, 708]`: 26% waste.
- Every other batch is 0.2-6% waste.

The 320 minimum never applies on these pages, because no batch's widest crop is under 320.

### Inference time vs batch shape (rec model, random input, median of 7, `X4Probe.step1`)

| n \ w | 80 | 160 | 320 | 640 | 1280 | 2560 |
|---|---|---|---|---|---|---|
| 1 | 9.7 | 13.1 | 22.7 | 41.2 | 62.6 | 121 |
| 2 | 15.7 | 31.7 | 39.6 | 76.8 | 150 | 276 |
| 4 | 20.6 | 29.7 | 50.0 | 98.4 | 202 | 373 |
| 6 | 35.5 | 54.8 | 98.8 | 165 | 315 | 716 |
| 8 | 54.2 | 72.5 | 123 | 198 | 392 | 770 |
| 12 | 56.1 | 91.3 | 153 | 276 | 575 | - |
| 16 | 69.3 | 115 | 197 | 415 | 1189 | - |

(ms, median. The committed bench case repeats part of this grid: n=6 w=880 221.8 ms median,
214.2 ms min; n=12 w=880 384.1 ms median, 346.8 ms min.)

- Time grows linearly with total columns (n x w) once a tensor has about 1,000 columns or more:
  about 36-48 ms per 1,000 columns. It is not linear for small tensors.
- The fixed cost per `session.run` is about 5-8 ms (n=1 w=80 takes 9.7 ms). twocol makes 21 calls,
  so its fixed cost is about 0.1-0.17 s of 4.8 s.
- Batch size is a weak lever: n=4, 8 and 12 cost 36-40 ms per 1,000 columns at w>=320, against
  41-51 ms for n=6. That is a 5-15% gap, and it is within the noise of this host.

### What decides recognition results (`X4Probe.sensitivity`, `invarianceAndThreads`, `narrowCrops`)

1. **Batch partners at a fixed width do not matter.** Each of the 189 fixture crops was run alone,
   padded to its current batch's width: no text differences, and confidence deltas of at most
   0.0001 points (last bits).
2. **The padded width matters a lot.** Check: 567 lines from the 3 full pages plus 9 random 70%
   subsets (3 per page), with the current plan as reference:

   | candidate | lines | text diffs | conf delta max / mean (points) |
   |---|---|---|---|
   | (a) sorted, batch 6, min 320 (current) | 567 | reference | |
   | same with no minimum width | 567 | 0 | 0 / 0 (the minimum never applies here) |
   | each crop alone at its own width (min 320) | 567 | 2 | 7.68 / 0.259 |
   | each crop alone, no minimum | 567 | 2 | 7.68 / 0.269 |
   | (b) fixed batches of 12 | 567 | 1 | 8.09 / 0.171 |
   | (b) area cap 6x320 columns, max 16 per batch | 567 | 2 | 7.68 / 0.219 |
   | (b) area cap 2400 columns, max 6 per batch | 567 | 1 | 7.68 / 0.196 |
   | (b) area cap 3840 columns, max 12 per batch | 567 | 2 | 7.68 / 0.206 |

   Every flip is the same borderline line on twocol: `version 1 or later` vs `version 1or later`.
   It flips both ways, depending on which subset the page holds and so on how its batch is padded.
   On the 3 full pages alone no candidate changed any text. The 567-line check is what tells them
   apart.
3. **The 320-column minimum is load-bearing.** Narrow crops were made by cutting every fixture
   box into 5 or 8 equal pieces (2,457 crops). With the minimum (current) and without it, 748
   crops (30%) read differently, and confidence moved by up to 99 points (mean 7.8). Without the
   minimum, recognition of the narrow-crop pages is 1.0-2.4x faster: twocol cut in 8 goes from
   15.5 s to 6.5 s. The text changes, and the pieces end in cut letters, so this check cannot tell
   which width reads better.

### Thread count (host only, n=6 w=880, one session per setting)

| intra-op threads | 1 | 2 | 3 | 4 (current) | 6 | 8 |
|---|---|---|---|---|---|---|
| median ms | 551 | 284 | 226 | 212 | 142 | 287 |
| min ms | 507 | 270 | 216 | 191 | 139 | 193 |

On this 8-core x86 host, 6 threads beats 4 by 1.5x. 8 threads is worse, because other workers
share the machine. This says nothing about a phone (arm64, big.LITTLE): not shipped.

## Before / after per page

No pipeline change was committed, so the shipped "after" is the "before". The forgone candidates,
interleaved in one session (A, B, C, ... repeated 7 times, recognition calls only,
`X4Probe.planTiming`):

| page | plan | calls | columns fed | median | min | factor vs current (median) |
|---|---|---|---|---|---|---|
| paras-300 | current (batch 6) | 4 | 31,176 | 1474 ms | 1328 ms | 1.0x |
| paras-300 | batch 12 | 2 | 32,010 | 1342 ms | 1253 ms | 1.10x |
| paras-300 | new batch when width > 1.3x batch's first | 6 | 29,309 | 1273 ms | 1234 ms | 1.16x |
| paras-300 | area cap 2400, max 6 | 20 | 28,479 | 1419 ms | 1368 ms | 1.04x |
| twocol-300 | current (batch 6) | 21 | 107,998 | 4580 ms | 4397 ms | 1.0x |
| twocol-300 | batch 12 | 11 | 109,048 | 4102 ms | 3840 ms | 1.12x |
| twocol-300 | new batch when width > 1.3x batch's first | 22 | 107,304 | 4746 ms | 4470 ms | 0.97x |
| twocol-300 | area cap 3840, max 12 (as coded: about 4 per batch) | 32 | 107,502 | 4288 ms | 4133 ms | 1.07x |
| twocol-300 | area cap 2400, max 6 | 58 | 107,151 | 6136 ms | 5537 ms | 0.75x |

The best padding-only saving on these pages is 1.7% (twocol) and 9.6% (paras) of the columns.
The time is still bound by ORT compute per column, which the batch plan cannot reduce.

## Memory bound

Unchanged. A batch tensor holds at most `REC_BATCH x 3 x 48 x BoxSampler.MAX_WIDTH`
= 6 x 3 x 48 x 3200 floats = 11.06 MB. Batches of 12 would double that, to 22.1 MB, for pages
with very long lines, unless the plan also caps total columns.

## Comparison result (acceptance check)

- The committed code changes only a comment in `PaddlePipeline.kt` (plus a bench case), so
  recognition is byte-identical: 0 text differences, 0 mark or correction differences by
  construction.
- The OCR suite passes (see the report).
- All candidates were compared line by line on 567 lines (table above), plus 2,457 narrow crops
  for the minimum width. Every pipeline candidate changed at least one line's text, so none
  qualifies.

## Proposals for the owner

1. **Batches of 12 (or a cap of about 10,000 columns per batch).** Measured 1.12x on the rec
   step of twocol and 1.10x on paras. It flips one borderline line (`1 or` / `1or`) in 1 of the 12
   page variants, in the direction of the correct text in that case. It needs the owner to accept
   results that depend on the batch plan (they already do: the current plan flips the same line
   depending on what else is on the page) and a check on the device. Memory: up to 22 MB per tensor
   unless capped.
2. **Split the first batch when its widths spread a lot** (for example, a new batch when a crop is
   more than 1.3x wider than the batch's first). Measured 1.16x on paras, nothing on twocol. It
   changes the width of the page's narrowest crops, so it is a results change.
3. **Thread count.** On the host, 6 threads beats 4 by 1.5x. A phone needs its own measurement
   (big cores only, for example 2 or 4, with thread affinity). It is a hypothesis until measured on
   a device.
4. **Dropping the 320 minimum is not recommended.** It is a 1.0-2.4x gain on pages of short crops,
   but it changes 30% of narrow-crop readings. It would need an accuracy study against ground
   truth, not an equality check.
5. Out of scope here, and the remaining real levers: an int8 rec model and the XNNPACK EP. Both
   change native compute per column, which is what bounds the step now.

The throwaway probe (`X4Probe`) was not committed. Its source is kept outside the repo, in the
worker's scratchpad.

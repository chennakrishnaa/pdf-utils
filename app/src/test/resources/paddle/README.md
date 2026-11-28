# PaddleOCR fixtures (PA1)

Recorded with the real PP-OCRv5 models on one synthetic page, for `PaddleRecordedTest`. No model
file is in the test resources (since PA3 the models ship in `src/main/assets/paddle/`); these are model outputs on made-up text.

| file | what |
|---|---|
| `page.gray.gz` | the synthetic page, 840 x 420 gray (int32 BE width, height, then bytes; gzip) |
| `det_resized.gray.gz` | the page after the prototype's Pillow 13.0.0 BILINEAR resize to 832 x 416 (same layout) |
| `det_prob.u8.gz` | the detection model's probability map, **quantised to uint8** (`round(p*255)`; int32 BE h, w, then bytes). The Python reference ran on the dequantised map `q/255`, so Kotlin and Python see the same map |
| `rec_batches.bin.gz` | per recognition batch: n, width, steps (int32 BE), the batch input channel 0 quantised `round((v+1)*127.5)`, then per crop the argmax (int16) and max probability (float32) at each time step |
| `expected.txt` | the prototype's result in reading order: `newParagraph TAB line score TAB text` (PA3: the flags of the last two lines were changed from 1 to 0 by hand; the prototype flags every XY-cut block, the Kotlin pipeline now flags only real gaps and column changes, `ReadingOrder.paragraphStarts`) |
| `en_dict.txt` | the English recognition model's character list (ONNX metadata key `character`, trailing newline stripped; 436 entries, identical to `ppocrv5_en_dict.txt` SHA-256 e025a66d31f327ba0c232e03f407ae8d105e1e709e7ccb3f408aa778c24e70d6) |

Models (RapidOCR 3.10.0 ONNX conversions of PaddleOCR PP-OCRv5, Apache-2.0):

- `ch_PP-OCRv5_det_mobile.onnx` SHA-256 `4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae`
  (https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5/det/ch_PP-OCRv5_det_mobile.onnx)
- `en_PP-OCRv5_rec_mobile.onnx` SHA-256 `c3461add59bb4323ecba96a492ab75e06dda42467c9e3d0c18db5d1d21924be8`
  (https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5/rec/en_PP-OCRv5_rec_mobile.onnx)

These `.onnx` files are the sources. Since R1b the app ships them **converted to ORT format**
(`src/main/assets/paddle/`), because the app's minimal ONNX Runtime build (`app/libs/`,
`scripts/build-onnxruntime.sh`) reads only ORT-format models and contains only the kernels these two
models need:

- `ch_PP-OCRv5_det_mobile.ort` SHA-256 `e69ee8240f9878f7ab8d4077c2789c90f8fb829054d27ec05251e62cbee015ba` (4,987,536 bytes)
- `en_PP-OCRv5_rec_mobile.ort` SHA-256 `273dd7a1b7597d3ba1f90d53b3cbf39b2ec51506b2b3e0268d8e3f01b9fa157b` (8,032,232 bytes)

Conversion (the "models" step of `scripts/build-onnxruntime.sh`; Python 3.12 venv with onnxruntime
1.32.0, flatbuffers 25.9.23, onnx 1.23.2, protobuf 7.36.2; the two `.onnx` files in `models/`):

```sh
python -I -m onnxruntime.tools.convert_onnx_models_to_ort --output_dir ortm \
  --optimization_style Fixed --enable_type_reduction --target_platform arm models
```

It also writes `required_operators_and_types.config`, committed as
`scripts/onnxruntime/required_operators_and_types.config`: a model change means converting again,
committing the new config and rebuilding the runtime. The recorded fixtures below were made with the
`.onnx` files on the full onnxruntime wheel; `PaddleOrtEndToEndTest` runs the shipped `.ort` files
on the desktop `com.microsoft.onnxruntime:onnxruntime:1.32.0` (a full build). When the runtime was
built (R1a), a linux x86_64 build with the app's exact minimal configuration ran the `.ort` files
against the full runtime on the `.onnx` files: largest output difference 1.3e-4 (detection) and
1.1e-4 (recognition), 95 of 95 crops gave identical text, 0 of 16,906 argmax steps differed. That host
build is not part of the repository; the arm64 library has not been run anywhere.

Environment: CPython 3.12, onnxruntime 1.32.0 (CPU, 1 thread), numpy 2.5.5, pillow 13.0.0, scipy 1.18.1
(labelling only), font `/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf` (Debian/Ubuntu `fonts-dejavu-core`).

## Regenerate

```sh
python3 -m venv venv && venv/bin/pip install onnxruntime==1.32.0 numpy==2.5.5 pillow==13.0.0 scipy==1.18.1
mkdir -p tools models
# save the two scripts below as tools/paddle_min.py and record_paddle.py, download the two models into models/
sha256sum models/*.onnx
venv/bin/python -I record_paddle.py tools models app/src/test/resources/paddle
```

`record_paddle.py` (draws the page, wraps the two sessions to quantise / record, runs the prototype,
then the prototype's XY-cut reading order on the unrounded boxes, keeping block boundaries):

```python
"""Record the PA1 end-to-end fixtures: python -I record_paddle.py TOOLS_DIR MODELS_DIR OUT_DIR
TOOLS_DIR holds paddle_min.py (the prototype, unchanged). Writes into OUT_DIR:
  page.gray.gz        synthetic page: int32 BE width, height, then width*height gray bytes
  det_resized.gray.gz the page after the prototype's PIL BILINEAR resize to the detection size (same layout)
  det_prob.u8.gz      int32 BE h, w, then round(prob*255) per pixel (the model's map, quantised to uint8)
  rec_batches.bin.gz  int32 nBatches; per batch int32 n, width, steps; n*48*width bytes of the batch
                      input (channel 0, round((v+1)*127.5)); per crop: steps int16 argmax, steps float32 max
  expected.txt        one row per line in reading order: newParagraph(0/1) TAB score TAB text
  en_dict.txt         the rec model's metadata 'character' list, one entry per line
The prototype runs on the DEQUANTISED map (q/255), so Kotlin and Python see the same detection input."""
import sys, os, gzip, struct
import numpy as np
from PIL import Image, ImageDraw, ImageFont
tools, models, out = sys.argv[1:4]
sys.path.insert(0, tools)
import paddle_min as pm
os.makedirs(out, exist_ok=True)

# 1. the synthetic page: two blocks of made-up sentences, the fifth line rotated 3 degrees
W, H = 840, 420
img = Image.new("L", (W, H), 255); dr = ImageDraw.Draw(img)
font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 20)
top = ["The quiet harbour opened at seven every morning.",
       "Fresh bread and warm tea waited for the early sailors.",
       "Nobody remembered who painted the blue door."]
for k, t in enumerate(top): dr.text((40, 30 + 25 * k), t, fill=0, font=font)
dr.text((40, 220), "Chapter two: the lighthouse keeper counted 42 gulls.", fill=0, font=font)
strip = Image.new("L", (620, 40), 255)
ImageDraw.Draw(strip).text((10, 8), "A small boat drifted past the northern rocks.", fill=0, font=font)
strip = strip.rotate(3, resample=Image.BICUBIC, expand=True, fillcolor=255)
img.paste(strip, (30, 248))
dr.text((40, 330), "Tickets cost $5.50 at the wooden kiosk today.", fill=0, font=font)
gray = np.asarray(img).copy()


def dump(name, head, payload):
    with gzip.GzipFile(os.path.join(out, name), "wb", mtime=0) as f:
        f.write(struct.pack(">" + "i" * len(head), *head)); f.write(payload)


dump("page.gray.gz", (W, H), gray.tobytes())
small, _, _ = pm.det_resize(gray, 1600)
dump("det_resized.gray.gz", (small.shape[1], small.shape[0]), small.tobytes())

det = pm.session(os.path.join(models, "ch_PP-OCRv5_det_mobile.onnx"), 1)
rec = pm.session(os.path.join(models, "en_PP-OCRv5_rec_mobile.onnx"), 1)
chars_raw = rec.get_modelmeta().custom_metadata_map["character"].rstrip("\n").split("\n")  # 436 entries
with open(os.path.join(out, "en_dict.txt"), "w", encoding="utf-8") as f: f.write("\n".join(chars_raw) + "\n")
chars = ["<blank>"] + chars_raw + [" "]


class QuantDet:
    def __init__(s, sess): s.sess = sess
    def get_inputs(s): return s.sess.get_inputs()
    def run(s, o, feed):
        p = s.sess.run(o, feed)[0]
        q = np.clip(np.rint(p[0, 0] * 255), 0, 255).astype(np.uint8)
        dump("det_prob.u8.gz", q.shape, q.tobytes())
        return [(q.astype(np.float32) / 255)[None, None]]


batches = []


class RecRec:
    def __init__(s, sess): s.sess = sess
    def get_inputs(s): return s.sess.get_inputs()
    def run(s, o, feed):
        x = list(feed.values())[0]; P = s.sess.run(o, feed)[0]
        batches.append((x, P)); return [P]


boxes = pm.detect(QuantDet(det), gray, 1600)
res = pm.recognize(RecRec(rec), chars, gray, boxes)
buf = [struct.pack(">i", len(batches))]
for x, P in batches:
    n, _, _, w = x.shape; T = P.shape[1]
    buf.append(struct.pack(">iii", n, w, T))
    buf.append(np.clip(np.rint((x[:, 0] + 1) * 127.5), 0, 255).astype(np.uint8).tobytes())
    for k in range(n):
        buf.append(P[k].argmax(1).astype(">i2").tobytes()); buf.append(P[k].max(1).astype(">f4").tobytes())
with gzip.GzipFile(os.path.join(out, "rec_batches.bin.gz"), "wb", mtime=0) as f: f.write(b"".join(buf))

# 2. reading order: eval_ocr.py's xycut / group_simple on the unrounded boxes, keeping block boundaries
items = [{"box": b[:4], "quad": b[5], "text": t, "score": float(np.mean(p)) if p else 0.0} for b, (t, p) in zip(boxes, res)]


def geom(it):
    q = np.array(it["quad"], float); xc, yc = q[:, 0].mean(), q[:, 1].mean()
    h = (np.hypot(*(q[3] - q[0])) + np.hypot(*(q[2] - q[1]))) / 2
    dx, dy = q[1] - q[0]
    return xc, yc, h, (dy / dx if abs(dx) > 1e-6 else 0.0)


def group_simple(items):
    rows = []
    for it in sorted(items, key=lambda i: geom(i)[1]):
        xc, yc, h, sl = geom(it)
        for r in rows:
            rx, ry, rh, rs = r["g"]
            if abs(yc - (ry + rs * (xc - rx))) < 0.5 * min(h, rh): r["its"].append(it); break
        else: rows.append({"g": (xc, yc, h, sl), "its": [it]})
    rows.sort(key=lambda r: r["g"][1])
    return [[sorted(r["its"], key=lambda i: i["box"][0]) for r in rows]]   # one block of rows


def xycut(items, depth=0):
    if len(items) <= 1 or depth > 40: return group_simple(items)
    hs = np.median([geom(i)[2] for i in items]); best = None
    for axis in (1, 0):
        iv = sorted((i["box"][axis], i["box"][axis + 2]) for i in items); end = iv[0][1]
        for a, b in iv[1:]:
            g = a - end
            if g > 0 and (axis == 1 or g >= 1.0 * hs) and (best is None or g > best[0]): best = (g, axis, (end + a) / 2)
            end = max(end, b)
    if best is None: return group_simple(items)
    _, axis, cut = best
    A = [i for i in items if (i["box"][axis] + i["box"][axis + 2]) / 2 < cut]; B = [i for i in items if i not in A]
    if axis == 0:
        def linelike(G):
            w = max(i["box"][2] for i in G) - min(i["box"][0] for i in G)
            return np.median([i["box"][2] - i["box"][0] for i in G]) >= 0.4 * w
        if not (linelike(A) and linelike(B)):
            iv = sorted((i["box"][1], i["box"][3]) for i in items); end = iv[0][1]; cuts = []
            for a, b in iv[1:]:
                if a > end: cuts.append((end + a) / 2)
                end = max(end, b)
            if not cuts: return group_simple(items)
            groups = [[] for _ in range(len(cuts) + 1)]
            for i in items: groups[sum((i["box"][1] + i["box"][3]) / 2 > c for c in cuts)].append(i)
            return [blk for g in groups if g for blk in group_simple(g)]
    return xycut(A, depth + 1) + xycut(B, depth + 1)


lines = []
for bi, blk in enumerate(xycut(items) if items else []):
    first = True
    for row in blk:
        words = [w for it in row for w in it["text"].split(" ") if w]
        if not words: continue
        sc = [it["score"] for it in row if it["text"].split()]
        lines.append(f"{1 if bi > 0 and first else 0}\t{min(sc):.6f}\t{' '.join(words)}"); first = False
        print(lines[-1], "| boxes", [(round(it["score"], 4), it["text"]) for it in row], file=sys.stderr)
with open(os.path.join(out, "expected.txt"), "w", encoding="utf-8") as f: f.write("\n".join(lines) + "\n")
```

`tools/paddle_min.py` (the measured prototype, unchanged; `record_paddle.py` uses `session`,
`det_resize`, `detect` and `recognize`):

```python
"""Minimal PP-OCRv5 pipeline: onnxruntime + numpy + PIL resize + connected-component labelling.
No OpenCV. Mirrors what a Kotlin port would do.

Usage: paddle_min.py --det DET.onnx --rec REC.onnx --dict DICT.txt --threads N --det-side L out.json img1.pgm [img2 ...]
Writes per image: list of boxes [x0,y0,x1,y1], det score, text, per-char probs, line score; plus timings."""
import argparse, json, time, os, sys
import numpy as np
import onnxruntime as ort
from PIL import Image
from scipy import ndimage  # used ONLY for 8-connected component labelling (a ~40-line two-pass CCL in Kotlin)

DET_MEAN = np.array([0.485, 0.456, 0.406], np.float32)
DET_STD = np.array([0.229, 0.224, 0.225], np.float32)
DB_THRESH, BOX_THRESH, UNCLIP, MIN_SIZE = 0.3, 0.6, 1.5, 3
REC_H, REC_MIN_W, REC_BATCH = 48, 320, 6
BOX_MODE = "obb"  # "obb": oriented box from pixel moments; "aabb": axis-aligned


def session(path, threads):
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    so.inter_op_num_threads = 1
    so.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    so.enable_cpu_mem_arena = False
    return ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])


def det_resize(gray, side):
    """Scale so the longer side is <= side (side=0: keep), then round both sides to multiples of 32."""
    h, w = gray.shape
    r = min(1.0, side / max(h, w)) if side else 1.0
    nh, nw = max(32, int(round(h * r / 32)) * 32), max(32, int(round(w * r / 32)) * 32)
    im = Image.fromarray(gray).resize((nw, nh), Image.BILINEAR)
    return np.asarray(im), nh / h, nw / w


def detect(sess, gray, side):
    small, ry, rx = det_resize(gray, side)
    x = (small.astype(np.float32) / 255.0)[..., None]
    x = (np.repeat(x, 3, axis=2) - DET_MEAN) / DET_STD          # gray replicated to 3 channels
    x = x.transpose(2, 0, 1)[None].astype(np.float32)
    prob = sess.run(None, {sess.get_inputs()[0].name: x})[0][0, 0]  # H x W probability map
    mask = prob > DB_THRESH
    lab, n = ndimage.label(mask, structure=np.ones((3, 3), bool))
    boxes = []
    H, W = gray.shape
    for i, sl in enumerate(ndimage.find_objects(lab)):
        if sl is None: continue
        y0, x0 = sl[0].start, sl[1].start
        ys, xs = np.nonzero(lab[sl] == i + 1)
        if len(xs) < 4: continue
        score = float(prob[sl][ys, xs].mean())                     # mean prob over the component's pixels
        if score < BOX_THRESH: continue
        xs = xs + x0 + 0.5; ys = ys + y0 + 0.5
        if BOX_MODE == "aabb":
            ang = 0.0
        else:                                                      # orientation from second moments (PCA)
            cx, cy = xs.mean(), ys.mean()
            sxx, syy, sxy = ((xs - cx) ** 2).mean(), ((ys - cy) ** 2).mean(), ((xs - cx) * (ys - cy)).mean()
            ang = 0.5 * np.arctan2(2 * sxy, sxx - syy)
        c, s = np.cos(ang), np.sin(ang)
        u = xs * c + ys * s; v = -xs * s + ys * c                  # coordinates along / across the text line
        u0, u1, v0, v1 = u.min() - 0.5, u.max() + 0.5, v.min() - 0.5, v.max() + 0.5
        w, h = u1 - u0, v1 - v0
        if min(w, h) < MIN_SIZE: continue
        d = w * h * UNCLIP / (2.0 * (w + h))                       # Paddle unclip distance for a rectangle
        u0, u1, v0, v1 = u0 - d, u1 + d, v0 - d, v1 + d
        if min(u1 - u0, v1 - v0) < MIN_SIZE + 2: continue
        # corners back to image coordinates of the original page (tl, tr, br, bl)
        pts = []
        for uu, vv in ((u0, v0), (u1, v0), (u1, v1), (u0, v1)):
            pts.append(((uu * c - vv * s) / rx, (uu * s + vv * c) / ry))
        pts = [(min(max(px, 0), W), min(max(py, 0), H)) for px, py in pts]
        X = [p[0] for p in pts]; Y = [p[1] for p in pts]
        boxes.append([min(X), min(Y), max(X), max(Y), score, pts])
    return boxes


def load_dict(path):
    chars = [l.rstrip("\r\n") for l in open(path, encoding="utf-8")]
    return ["<blank>"] + chars + [" "]


def rec_prep(gray, b):
    """Sample the (possibly rotated) box straight to height 48 with bilinear interpolation."""
    (ax, ay), (bx, by), _, (dx, dy) = b[5]
    bw, bh = np.hypot(bx - ax, by - ay), np.hypot(dx - ax, dy - ay)
    nw = max(1, int(np.ceil(REC_H * bw / max(bh, 1))))
    # area-average first when shrinking a lot (PIL BILINEAR on an upright crop does this); for rotated boxes
    # pre-shrink the page region by an integer factor, then sample bilinearly.
    f = max(1, int(bh / REC_H / 1.5))
    x0, y0 = int(min(ax, bx, dx, b[5][2][0])), int(min(ay, by, dy, b[5][2][1]))
    x1, y1 = int(np.ceil(max(ax, bx, dx, b[5][2][0]))) + 1, int(np.ceil(max(ay, by, dy, b[5][2][1]))) + 1
    reg = gray[y0:y1, x0:x1].astype(np.float32)
    if f > 1:
        hh, ww = reg.shape[0] // f * f, reg.shape[1] // f * f
        reg = reg[:hh, :ww].reshape(hh // f, f, ww // f, f).mean((1, 3))
    gu = (np.arange(nw) + 0.5) / nw; gv = (np.arange(REC_H) + 0.5) / REC_H
    X = ax + np.outer(np.ones(REC_H), gu) * (bx - ax) + np.outer(gv, np.ones(nw)) * (dx - ax)
    Y = ay + np.outer(np.ones(REC_H), gu) * (by - ay) + np.outer(gv, np.ones(nw)) * (dy - ay)
    X = (X - x0) / f - 0.5; Y = (Y - y0) / f - 0.5
    X = np.clip(X, 0, reg.shape[1] - 1.001); Y = np.clip(Y, 0, reg.shape[0] - 1.001)
    xi, yi = X.astype(int), Y.astype(int); fx, fy = X - xi, Y - yi
    im = (reg[yi, xi] * (1 - fx) * (1 - fy) + reg[yi, xi + 1] * fx * (1 - fy)
          + reg[yi + 1, xi] * (1 - fx) * fy + reg[yi + 1, xi + 1] * fx * fy)
    return (im / 255.0 - 0.5) / 0.5                                 # rec normalisation: mean 0.5, std 0.5


def recognize(sess, chars, gray, boxes):
    crops = [rec_prep(gray, b) for b in boxes]
    order = np.argsort([c.shape[1] for c in crops])
    out = [None] * len(crops)
    for s in range(0, len(order), REC_BATCH):
        idx = order[s:s + REC_BATCH]
        W = max(REC_MIN_W, max(crops[i].shape[1] for i in idx))
        batch = np.zeros((len(idx), 3, REC_H, W), np.float32)        # pad right with 0 (= mid grey after norm)
        for k, i in enumerate(idx):
            batch[k, :, :, :crops[i].shape[1]] = crops[i][None]
        P = sess.run(None, {sess.get_inputs()[0].name: batch})[0]    # N x T x C, already softmaxed
        for k, i in enumerate(idx):
            am, mx = P[k].argmax(1), P[k].max(1)
            txt, probs, prev = [], [], 0
            for t, c in enumerate(am):
                if c != 0 and c != prev and c < len(chars):
                    txt.append(chars[c]); probs.append(float(mx[t]))
                prev = c
            out[i] = ("".join(txt), probs)
    return out


def run_page(det, rec, chars, gray, side):
    t0 = time.perf_counter()
    boxes = detect(det, gray, side)
    t1 = time.perf_counter()
    res = recognize(rec, chars, gray, boxes) if boxes else []
    t2 = time.perf_counter()
    items = []
    for b, (txt, probs) in zip(boxes, res):
        items.append({"box": [round(v, 1) for v in b[:4]], "quad": [[round(x, 1), round(y, 1)] for x, y in b[5]], "det": round(b[4], 4), "text": txt,
                      "probs": [round(p, 4) for p in probs],
                      "score": round(float(np.mean(probs)), 4) if probs else 0.0})
    return items, t1 - t0, t2 - t1


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--det"); ap.add_argument("--rec"); ap.add_argument("--dict")
    ap.add_argument("--threads", type=int, default=1); ap.add_argument("--det-side", type=int, default=960)
    ap.add_argument("--box", default="obb"); ap.add_argument("out"); ap.add_argument("imgs", nargs="+")
    a = ap.parse_args()
    BOX_MODE = a.box
    det, rec = session(a.det, a.threads), session(a.rec, a.threads)
    chars = load_dict(a.dict)
    result = {}
    for p in a.imgs:
        gray = np.asarray(Image.open(p).convert("L"))
        items, td, tr = run_page(det, rec, chars, gray, a.det_side)
        result[os.path.basename(p)] = {"items": items, "t_det": round(td, 3), "t_rec": round(tr, 3), "size": list(gray.shape)}
        print(os.path.basename(p), len(items), "boxes", f"det {td:.2f}s rec {tr:.2f}s", file=sys.stderr)
    json.dump(result, open(a.out, "w"))
```

## Synthetic A4 pages (PA3, `pages/`)

For `PaddleOrtEndToEndTest` (the real models through ONNX Runtime). Each is an 8-bit gray PNG
at 300 dpi (2480 x 3509) with its ground truth in reading order (a blank line = a paragraph
break). No text comes from any user document.

| file | content | made by |
|---|---|---|
| `twocol-300.png`, `twocol.txt` | two columns, Helvetica 9 pt, 62 lines each, no gaps (truth: left column then right) | the PA prototype's `gen_pages.py` (PyMuPDF; words of this repository's notices) |
| `symbols-300.png`, `symbols.txt` | 44 lines of digits, punctuation, e-mail-like and URL-like strings, DejaVu Sans 8 to 12 pt | the same script |
| `paras-300.png`, `paras.txt` | a 16 pt heading and five paragraphs of Helvetica 11 pt, one empty line between paragraphs | `gen_paras.py` below, on this repository's `LICENSE` |

```python
"""Synthetic A4 page with real paragraph gaps (text: the AGPL licence words). Usage: gen_paras.py LICENSE OUTDIR"""
import sys, os
import pymupdf as fitz
from PIL import Image
src, out = sys.argv[1], sys.argv[2]
words = [w for w in open(src, encoding="utf-8").read().split() if w.isascii() and w.isprintable() and not any(c in w for c in "`|#*[]()<>_{}\\\"")]
W, H = 595, 842
helv = fitz.Font("helv")
def wrap(ws, size, width):
    lines, cur = [], []
    for w in ws:
        t = " ".join(cur + [w])
        if cur and helv.text_length(t, fontsize=size) > width:
            lines.append(" ".join(cur)); cur = [w]
        else: cur.append(w)
    if cur: lines.append(" ".join(cur))
    return lines
doc = fitz.open(); pg = doc.new_page(width=W, height=H)
truth = []; y = 72; pos = 200
pg.insert_text((60, y), "Terms and Conditions", fontsize=16, fontname="hebo"); truth += ["Terms and Conditions", ""]; y += 30
for n in (60, 45, 80, 30, 70):
    lines = wrap(words[pos:pos + n], 11, W - 120); pos += n
    for l in lines:
        pg.insert_text((60, y), l, fontsize=11, fontname="helv"); y += 14
    truth += lines + [""]
    y += 14  # one empty line between paragraphs
open(os.path.join(out, "paras.txt"), "w").write("\n".join(truth).rstrip("\n") + "\n")
pix = pg.get_pixmap(dpi=300, colorspace=fitz.csGRAY)
Image.frombytes("L", (pix.width, pix.height), pix.samples).save(os.path.join(out, "paras-300.png"), optimize=True)
```

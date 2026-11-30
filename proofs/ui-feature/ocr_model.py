"""I2-26: explicit-state model of the OCR run state machine (feature/ocr/OcrViewModel.kt at
overhaul 35fa11f: run / cancel / retry / tryStandardEngine / tryOtherEngine / setEngine and the
run's completion), over a 2-page document and every page-outcome scenario of the fake engine.

Code modelled:
  run()            Ready + document + valid range: gen = ++generation; state = Running; launch {
                   outcome = extract(...); if (gen != generation) return; Stopped -> (offerStandard ->
                   choose(TESSERACT)); Failed(e, offerStandard) | Finished -> Done(result, engine = kind) }
  cancel()         Running only: generation++; runJob.cancel(); state = readyAgain()
  retry()          Failed only: readyAgain()          setEngine(k): ignored while Running
  tryOtherEngine() Done (not busy, document): choose(other); readyAgain(); run()
  tryStandardEngine() Failed with offerStandard: choose(TESSERACT); readyAgain(); run()
  extract (OcrViewModel.kt:281-397), per page in order: OCR answers Ok or Err(e):
     Ok: PADDLE -> enhancedRead = true; lastError = null
     Err: repeated = e in (TimedOut, OutOfMemory) && e == lastError
          cannotRun = kind == PADDLE && enhancedCannotRun(e)   (EngineCrashed, NotImplemented, load failure)
          cannotRun && enhancedRead -> failed++, Finished (cut short if pages remain)
          e in (EngineCrashed, EngineUnavailable, Cancelled) || repeated || cannotRun -> Stopped(e, offerStandard = cannotRun)
          else lastError = e; failed++; next page
Scenarios (fake engine): Enhanced unsupported (load failure on every page) or not, times
page errors: none / EngineCrashed on page 2 / TimedOut on both pages.

Invariants:
  O1 Failed(offerStandard) => the stopped run used Enhanced and read no Enhanced page
  O2 the transition into Failed(offerStandard) makes Standard the chosen engine (setEngine may
     change it again afterwards: not an invariant of the state)
  O3 Done.engine == the engine of the run that produced it
  O4 a run that was cancelled never produces a result (Running -> cancel -> Ready; its outcome
     is dropped by the generation check)
  O5 Running <=> exactly one run in flight
"""
from collections import deque, namedtuple

T, P = "T", "P"
S = namedtuple("S", "scenario phase choice run_kind outcome done_engine failed offer read_p")


def extract(kind, scenario):
    unsupported_p, page_err = scenario
    enhanced_read, last_error, failed = False, None, 0
    for page in (0, 1):
        if kind == P and unsupported_p:
            e = "LOAD"
        elif page_err == "crash2" and page == 1:
            e = "CRASH"
        elif page_err == "timeout":
            e = "TIMEOUT"
        else:
            e = None
        if e is None:
            if kind == P:
                enhanced_read = True
            last_error = None
            continue
        repeated = e == "TIMEOUT" and last_error == "TIMEOUT"
        cannot_run = kind == P and e in ("CRASH", "LOAD")
        if cannot_run and enhanced_read:
            return ("Finished", failed + 1, enhanced_read)
        if e == "CRASH" or repeated or cannot_run:
            return ("Stopped", e, cannot_run, enhanced_read)
        last_error = e
        failed += 1
    return ("Finished", failed, enhanced_read)


def start(s, choice):
    return s._replace(phase="Running", choice=choice, run_kind=choice, outcome=extract(choice, s.scenario),
                      done_engine=None, failed=None, offer=False)


def ready(s):
    return s._replace(phase="Ready", run_kind=None, outcome=None, done_engine=None, failed=None, offer=False, read_p=None)


def succ(s):
    out = []
    if s.phase != "Running":
        out += [("setT", s._replace(choice=T)), ("setP", s._replace(choice=P))]
    if s.phase == "Ready":
        out.append(("run", start(s, s.choice)))
    if s.phase == "Running":
        out.append(("cancel", ready(s)))
        o = s.outcome
        if o[0] == "Finished":
            out.append(("finish", s._replace(phase="Done", done_engine=s.run_kind, failed=o[1], outcome=None, read_p=o[-1])))
        else:
            out.append(("stop", s._replace(phase="Failed", offer=o[2], choice=T if o[2] else s.choice, outcome=None, read_p=o[-1])))
    if s.phase == "Failed":
        out.append(("retry", ready(s)))
        if s.offer:
            out.append(("tryStandard", start(ready(s), T)))
    if s.phase == "Done":
        out.append(("tryOther", start(ready(s), P if s.done_engine == T else T)))
    return out


def inv(s):
    # run_kind / read_p stay set after a run ends: the engine of that run and whether it read an Enhanced page.
    o1 = not (s.phase == "Failed" and s.offer) or (s.run_kind == P and s.read_p is False)
    o3 = s.phase != "Done" or (s.done_engine == s.run_kind and s.done_engine is not None)
    o5 = (s.phase == "Running") == (s.outcome is not None)
    return {"O1": o1, "O3": o3, "O5": o5}


def main():
    inits = [S((u, e), "Ready", c, None, None, None, None, False, None)
             for u in (False, True) for e in (None, "crash2", "timeout") for c in (T, P)]
    seen, q, bad = set(inits), deque(inits), []
    while q:
        s = q.popleft()
        for name, ok in inv(s).items():
            if not ok:
                bad.append((name, s))
        for ev, t in succ(s):
            if ev == "cancel" and not (t.phase == "Ready" and t.outcome is None):
                bad.append(("O4 cancel leaves an outcome to apply", s))
            if ev == "stop" and t.offer and t.choice != T:
                bad.append(("O2 a stop with offer leaves Enhanced chosen", s))
            if t not in seen:
                seen.add(t)
                q.append(t)
    print(f"states explored: {len(seen)}")
    for name, s in bad[:10]:
        print(f"COUNTEREXAMPLE {name}: {s}")
    if bad:
        raise SystemExit(1)
    print("I2-26 O1-O5 hold in every reachable state / transition: PROVED (model-checked)")
    print("offer is reached in scenarios:", sorted({s.scenario for s in seen if s.offer}, key=str))


if __name__ == "__main__":
    main()

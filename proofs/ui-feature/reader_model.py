"""I2-27: explicit-state model of the reader's document life cycle (feature/reader/ReaderViewModel.kt:
open / unlock / cancelPassword / close and the asynchronous completions), at overhaul 35fa11f.

Code modelled (one transition per handler; A9-style assumption: the ViewModel runs on the main
thread, so handler bodies and continuations are atomic):
  open(uri)        clearSelection(); closeSearch(); stopOpening(); gen = ++generation; state = Opening;
                   launch { result = reader.open(...); if (gen != generation) { close/discard result; return }
                            settle(result) }                                   (ReaderViewModel.kt:268-287)
  stopOpening()    openJob?.cancel(); locked?.let { reader.discard(it) }; locked = null   (:471-476)
  unlock(pw)       only when locked != null, state is Locked, !busy: state = Locked(busy); gen = generation;
                   launch { r = reader.unlock(pdf, pw); if (gen != generation) {close r; return}
                            wrong -> Locked(attempt+1, WRONG, busy=false); right -> locked = null; settle(r) }
  cancelPassword() only when Locked: stopOpening(); generation++; state = shown ?: Idle   (:322-333)
  settle(result)   Opened -> closeSession(); session = new; Open | Failed(locked) -> locked = pdf; Locked
                   | Failed -> closeSession(); Failed                                         (:335-353)
  close()          closeAll() (= clearSelection, stopOpening, closeSession); generation++; Idle (:356-361)

Every stale completion (gen != generation) only closes/discards what it produced, so in the model a
superseded request simply disappears (its pending field is cleared by the superseding event); the
JUnit tie checks that no copy of it is left on disk.

State: phase, session (a document is open behind the state), locked (a private copy waits for its
password), pend_open (kind of an open in flight), pend_unlock (an unlock in flight: right/wrong).
"""
from collections import deque, namedtuple

S = namedtuple("S", "phase session locked pend_open pend_unlock")
INIT = S("Idle", False, False, None, None)
OPEN_KINDS = ("plain", "locked", "fail")


def user(s):
    out = []
    for k in OPEN_KINDS:
        out.append(("open_" + k, s._replace(phase="Opening", locked=False, pend_open=k, pend_unlock=None)))
    if s.phase == "Locked" and s.locked and s.pend_unlock is None:
        for k in ("right", "wrong"):
            out.append(("unlock_" + k, s._replace(pend_unlock=k)))
    if s.phase == "Locked":
        out.append(("cancelPassword", s._replace(locked=False, pend_unlock=None, pend_open=None,
                                                 phase="Open" if s.session else "Idle")))
    out.append(("close", S("Idle", False, False, None, None)))
    return out


def asynchronous(s):
    out = []
    if s.pend_open == "plain":
        out.append(("openDone", s._replace(phase="Open", session=True, pend_open=None)))
    if s.pend_open == "locked":
        out.append(("openLocked", s._replace(phase="Locked", locked=True, pend_open=None)))
    if s.pend_open == "fail":
        out.append(("openFailed", s._replace(phase="Failed", session=False, pend_open=None)))
    if s.pend_unlock == "wrong":
        out.append(("unlockWrong", s._replace(pend_unlock=None)))
    if s.pend_unlock == "right":
        out.append(("unlockRight", s._replace(phase="Open", session=True, locked=False, pend_unlock=None)))
    return out


def inv(s):
    copies = int(s.session) + int(s.locked)
    return {
        "R1 Open => a session and no private copy": s.phase != "Open" or (s.session and not s.locked),
        "R2 Locked <=> a private copy waits": (s.phase == "Locked") == s.locked,
        "R3 Idle/Failed => nothing live, nothing in flight":
            s.phase not in ("Idle", "Failed") or (not s.session and not s.locked and s.pend_open is None and s.pend_unlock is None),
        "R4 an unlock in flight only for the waiting copy": s.pend_unlock is None or (s.phase == "Locked" and s.locked),
        "R5 an open in flight only while Opening, and alone": (s.pend_open is not None) == (s.phase == "Opening") and
            (s.pend_open is None or (s.pend_unlock is None and not s.locked)),
        "R6 at most 2 live copies; 2 only = Locked over a shown document": copies <= 1 or (s.phase == "Locked" and s.session),
    }


def main():
    seen, q, bad = {INIT}, deque([INIT]), []
    while q:
        s = q.popleft()
        for name, ok in inv(s).items():
            if not ok:
                bad.append((name, s))
        for _, t in user(s) + asynchronous(s):
            if t not in seen:
                seen.add(t)
                q.append(t)
    print(f"states explored: {len(seen)}")
    for name, s in bad[:10]:
        print(f"COUNTEREXAMPLE {name}: {s}")
    if bad:
        raise SystemExit(1)
    print("I2-27 R1-R6 hold in every reachable state: PROVED (model-checked)")
    rest = sorted({(s.phase, int(s.session) + int(s.locked)) for s in seen if s.pend_open is None and s.pend_unlock is None})
    print("at rest (phase, live copies on disk):", rest)


if __name__ == "__main__":
    main()

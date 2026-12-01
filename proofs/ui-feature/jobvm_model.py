"""I2-22: explicit-state model of core/JobViewModel.kt (the job/save/share state machine).

Model of the code (core/JobViewModel.kt; line refs at overhaul 6dd5126), one transition per
handler, run to completion (assumption A9: every handler and every coroutine continuation of
JobViewModel runs on the main thread, so the code between two suspension points is atomic):

  startJob        if (isRunning || isSaving) return; clearResult(); state = Running; runningJob = job
  job completes   Ready -> pending = out; lastResult = Ok; state = Done   |  Failed -> stateFor(error)
                  finally runningJob = null                                (stateFor(Cancelled) = Idle)
  cancel()        if (isSaving) return; runningJob?.cancel()
  job cancelled   catch: if (state is Running) state = Idle; finally runningJob = null
  save(dest)      if (isSaving) return; if (pending == null) {error; return}; Done? else return;
                  shareJob cancel+null; shareRequest = null;   (I2-23 fix)
                  state = Done(saving = true)          -> save completes: Done(saving = false)
  share()         Done && !saving && shareJob == null && pending != null -> shareJob = launch
  share completes if (pending !== output) return; shareRequest = request (or an error); shareJob = null
  onShareHandled  shareJob?.cancel(); shareRequest = null
  reset()         if saving return; if running { cancel(); return }; clearResult(); state = Idle
  invalidate      Failed || Done && !saving -> clearResult(); state = Idle
  clearResult()   shareJob cancel+null; shareRequest = null; pending = null; lastResult = null

Invariants checked in every reachable state:
  J1 pending != null <=> lastResult != null <=> state is Done
  J2 shareRequest != null => state is Done
  J3 state is Running <=> runningJob != null (isRunning)
  J4 saving => Done, pending != null, !isRunning
  J5 shareJob != null => Done
and I2-23: !(saving && (shareJob != null || shareRequest != null)) -- save() drops a share in flight
or not yet shown, and share() refuses while saving.
Then the reachable states projected on what a test can observe of the real ViewModel
(phase, saving, lastResult != null, isRunning, shareRequest != null) are printed; the JUnit test
InvariantsJobViewModelTest asserts each state the real ViewModel reaches is in this set.
"""
from collections import deque, namedtuple

S = namedtuple("S", "phase saving pending running cancelled outcome share_job share_req")
# phase: Idle | Running | Done | Failed ; outcome: the result the running job will produce (ok/fail)
INIT = S("Idle", False, False, False, False, None, False, False)


def clear(s):
    return s._replace(share_job=False, share_req=False, pending=False)


def succ(s):
    out = []
    # user events
    for ok in (True, False):                          # startJob with a job that will succeed / fail
        if not (s.running or s.saving):
            out.append(("run", clear(s)._replace(phase="Running", running=True, cancelled=False, outcome=ok)))
    if not s.saving and s.running:                    # cancel(): cancellation is delivered later
        out.append(("cancel", s._replace(cancelled=True)))
    if not s.saving and s.pending and s.phase == "Done":
        out.append(("save", s._replace(saving=True, share_job=False, share_req=False)))
    if s.phase == "Done" and not s.saving and not s.share_job and s.pending:
        out.append(("share", s._replace(share_job=True)))
    out.append(("shareHandled", s._replace(share_job=False, share_req=False)))
    if not s.saving:
        if s.running:
            out.append(("reset", s._replace(cancelled=True)))
        else:
            out.append(("reset", clear(s)._replace(phase="Idle")))
    if s.phase == "Failed" or (s.phase == "Done" and not s.saving):
        out.append(("invalidate", clear(s)._replace(phase="Idle")))
    # asynchronous completions
    if s.running and s.cancelled:
        out.append(("jobCancelled", s._replace(running=False, cancelled=False, outcome=None,
                                               phase="Idle" if s.phase == "Running" else s.phase)))
    if s.running and not s.cancelled:
        if s.outcome:
            out.append(("jobDone", s._replace(running=False, outcome=None, phase="Done", pending=True)))
        else:
            out.append(("jobFailed", s._replace(running=False, outcome=None, phase="Failed")))
    if s.saving:
        out.append(("saveEnds", s._replace(saving=False)))
    if s.share_job:
        for got in (True, False):                     # prepareShare gave a request / failed
            out.append(("shareEnds", s._replace(share_job=False, share_req=s.share_req or got)))
    return out


def inv(s):
    done = s.phase == "Done"
    j1 = s.pending == done                            # lastResult is set and cleared with pending
    j2 = (not s.share_req) or done
    j3 = (s.phase == "Running") == s.running
    j4 = (not s.saving) or (done and s.pending and not s.running)
    j5 = (not s.share_job) or done
    return {"J1": j1, "J2": j2, "J3": j3, "J4": j4, "J5": j5}


def no_share_while_saving(s):
    """I2-23 (the assumption behind share()'s `done.saving` guard): no share is prepared or shown
    while a save runs. Holds since save() cancels shareJob and clears shareRequest."""
    return not (s.saving and (s.share_job or s.share_req))


def main():
    seen = {INIT}
    parent = {INIT: None}
    q = deque([INIT])
    bad = []
    overlap = None
    while q:
        s = q.popleft()
        if overlap is None and not no_share_while_saving(s):
            overlap = s
        for name, ok in inv(s).items():
            if not ok:
                bad.append((name, s))
        for _, t in succ(s):
            if t not in seen:
                seen.add(t)
                parent[t] = (s, _)
                q.append(t)
    print(f"states explored: {len(seen)}")
    if bad:
        for name, s in bad[:10]:
            print(f"COUNTEREXAMPLE {name}: {s}")
        raise SystemExit(1)
    print("I2-22 J1-J5 hold in every reachable state: PROVED (model-checked)")
    if overlap is not None:
        trace, cur = [], overlap
        while parent[cur] is not None:
            cur, ev = parent[cur]
            trace.append(ev)
        print("I2-23 no share in flight/shown while saving: COUNTEREXAMPLE (shortest trace): " + " -> ".join(reversed(trace)))
        print("    reaches", overlap)
        raise SystemExit(1)
    print("I2-23 no share in flight/shown while saving holds in every reachable state: PROVED (model-checked)")
    proj = sorted({(s.phase, s.saving, s.pending, s.running, s.share_req) for s in seen})
    print("observable projection (phase, saving, lastResult!=null, isRunning, shareRequest!=null):")
    for p in proj:
        print("   ", p)


if __name__ == "__main__":
    main()

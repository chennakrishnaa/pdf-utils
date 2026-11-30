"""
Explicit-state models of the ordering invariants between RemoteEngine (UI process) and
EngineServer (engine process), explored exhaustively (every interleaving, breadth-first).
Entries I1-33, I1-34, I1-35 of docs/invariants/engine-core.md. Prints PROVED when no reachable
state violates the invariant, else the shortest trace to a violation.

Each model also runs a deliberately broken VARIANT of the mechanism the invariant rests on; the
variant must produce a counterexample, which shows the mechanism is load-bearing (and that the
checker can find violations at all).

As with the SMT scripts, the model is only as good as its transcription of the Kotlin lines
quoted below (tree at overhaul 1e9ec0a); RemoteOrderingTest ties each model to the real code.
"""
from collections import deque


def explore(init, succ, bad, name):
    """BFS over states; succ(s) yields (label, s'); bad(s) returns a message or None."""
    seen = {init: None}
    q = deque([init])
    while q:
        s = q.popleft()
        msg = bad(s)
        if msg:
            trace = []
            while s is not None:
                prev = seen[s]
                trace.append(prev[1] if prev else "init")
                s = prev[0] if prev else None
            print(f"{name}: COUNTEREXAMPLE ({msg}) after {list(reversed(trace))}")
            return False
        for label, t in succ(s):
            if t not in seen:
                seen[t] = (s, label)
                q.append(t)
    print(f"{name}: PROVED ({len(seen)} states)")
    return True


# ---------------------------------------------------------------------------------------------
# I1-33  A call accepts only the result of its own request; request ids strictly increase.
# remote/RemoteEngine.kt
#   :168  private var nextId = 1L                       (a field of RemoteEngine: not per session)
#   :464  val id = nextId++                             (under `lock`: calls are sequential)
#   :465  val events = LinkedBlockingQueue<Event>()     (a new queue per attempt)
#   :472-478  callback: progress/result offer to `events` only `if (requestId == id)`
#   :574-576  is Event.Result -> return Reply.Done(event.bundle)
#   a call gives up by cancel + kill (:596-608, killAndWait :668-681) and the next call binds again.
# remote/EngineServer.kt:94-109, :188-193  handle(id, ..., callback) ends with callback.result(id, reply)
#   (always the request's own id and own callback). Results travel as oneway calls on DIFFERENT
#   callback binders, so they may arrive in any order and arbitrarily late (after the call gave up).
# Adversary: besides the server's own results, any callback may be invoked with ANY issued id
# (a stale or misaddressed delivery); the filter must reject it.
# State: (call, nextId, ids, inflight, queues, outcomes)
#   inflight: frozenset of (callbackOwner, requestIdParam, payload)
N = 3


def model_a(filter_on=True, per_call_queue=True):
    init = (0, 1, (), frozenset(), (), ())

    def succ(s):
        call, nxt, ids, inflight, queues, outcomes = s
        out = []
        if call < N and len(ids) == call:  # start call: id = nextId++, new queue, send run(id)
            i = nxt
            new_inflight = set(inflight)
            new_inflight.add((i, i, i))                  # the server's own result for request i
            for j in ids:                                # adversarial stale/misaddressed deliveries
                new_inflight.add((i, j, j))
                new_inflight.add((j, i, j))
            out.append((f"call{call} sends id {i}", (call, nxt + 1, ids + (i,), frozenset(new_inflight), queues + ((),), outcomes)))
        for m in inflight:  # deliver one in-flight callback invocation
            owner, rid, payload = m
            rest = frozenset(inflight - {m})
            qs = list(queues)
            if (not filter_on) or rid == owner:
                k = ids.index(owner) if per_call_queue else len(ids) - 1  # shared: the current queue
                qs[k] = qs[k] + (payload,)
            out.append((f"deliver cb{owner}(id={rid}, payload={payload})", (call, nxt, ids, rest, tuple(qs), outcomes)))
        if call < len(ids) and len(outcomes) == call:
            k = call
            if queues[k]:  # take the first event of this call's queue: Done
                out.append((f"call{k} done with {queues[k][0]}", (call + 1, nxt, ids, inflight, queues, outcomes + ((ids[k], queues[k][0]),))))
            out.append((f"call{k} gives up", (call + 1, nxt, ids, inflight, queues, outcomes + ((ids[k], None),))))
        return out

    def bad(s):
        call, nxt, ids, inflight, queues, outcomes = s
        for own, got in outcomes:
            if got is not None and got != own:
                return f"call with id {own} accepted the result of request {got}"
        if any(b <= a for a, b in zip(ids, ids[1:])):
            return "ids not strictly increasing"
        return None

    return init, succ, bad


# ---------------------------------------------------------------------------------------------
# I1-34  On the server a request observes cancellation only through a cancel of its own id, and
#        (while the process lives) once it has observed it, it keeps observing it.
# remote/EngineServer.kt
#   :90   private val cancelledId = AtomicLong(Long.MIN_VALUE)
#   :140-142  override fun cancel(requestId: Long) { cancelledId.set(requestId) }
#   :167  override fun isCancelled(): Boolean = clientGone || cancelledId.get() == id
#   :64   worker = Executors.newSingleThreadExecutor   (requests run one at a time, in order)
#   IEngineService.aidl: `oneway void run(..)`, `oneway void cancel(..)`: oneway calls on one binder
#   object are delivered in the order sent, so run/cancel reach the service FIFO.
# Client (RemoteEngine): for call k it sends run(k), may send cancel(k) once (:596-603), and then
#   either receives the result or kills the process (:604-607, killAndWait). It never sends
#   cancel(j) for a j other than the current call. A kill resets the server state (new process).
# VARIANT kill_fails: the kill does not take effect and the next call reaches the same process.
STEPS = 2


def model_b(kill_works=True):
    # State: (call, phase), chan, (cancelledId, worker queue, running (id, steps) or None),
    #        done (ids with a result), cancelled_at (ids whose cancel reached this process)
    # phase 0 = run not sent, 1 = running (no cancel sent), 2 = cancel sent
    init = ((0, 0), (), (None, (), None), frozenset(), frozenset())

    def succ(s):
        (call, phase), chan, (cid, wq, run), done, got = s
        out = []
        if call < N:
            if phase == 0:
                out.append(("send run", ((call, 1), chan + (("run", call),), (cid, wq, run), done, got)))
            if phase == 1:
                out.append(("send cancel", ((call, 2), chan + (("cancel", call),), (cid, wq, run), done, got)))
            if phase in (1, 2) and call in done:
                out.append(("result received", ((call + 1, 0), chan, (cid, wq, run), done, got)))
            if phase == 2 and call not in done:  # cancel grace over: kill
                if kill_works:
                    out.append(("kill", ((call + 1, 0), (), (None, (), None), done | {call}, frozenset())))
                else:
                    out.append(("kill (fails)", ((call + 1, 0), chan, (cid, wq, run), done, got)))
        if chan:  # the binder thread handles the next oneway call (FIFO)
            (kind, i), rest = chan[0], chan[1:]
            if kind == "run":
                out.append((f"srv run({i})", ((call, phase), rest, (cid, wq + (i,), run), done, got)))
            else:
                out.append((f"srv cancel({i})", ((call, phase), rest, (i, wq, run), done, got | {i})))
        if run is None and wq:
            out.append((f"worker starts {wq[0]}", ((call, phase), chan, (cid, wq[1:], (wq[0], 0)), done, got)))
        if run is not None:
            i, steps = run
            if cid == i:  # isCancelled() true: the op returns Cancelled at this check
                out.append((f"{i} ends cancelled", ((call, phase), chan, (cid, wq, None), done | {i}, got)))
            elif steps + 1 >= STEPS:
                out.append((f"{i} finishes", ((call, phase), chan, (cid, wq, None), done | {i}, got)))
            else:
                out.append((f"{i} step", ((call, phase), chan, (cid, wq, (i, steps + 1)), done, got)))
        return out

    def bad(s):
        (call, phase), chan, (cid, wq, run), done, got = s
        if run is not None and run[0] in got and cid != run[0]:
            return f"request {run[0]} runs on after its cancel was overwritten (cancelledId = {cid})"
        return None

    # B1 (only its own cancel stops a request) holds by construction: isCancelled compares with
    # the request's own id (EngineServer.kt:167), as the model does; B2 (stickiness) is `bad`.
    return init, succ, bad


# ---------------------------------------------------------------------------------------------
# I1-35  A death of the engine during a call is never missed: the call either sees `lost` when it
#        starts (and retries) or finds Event.Lost in its own queue.
# remote/RemoteEngine.kt
#   Session (:137-147, all @Volatile):  fun markLost() { lost = true; events?.offer(Event.Lost) }
#   attempt (:465-470):   val events = LinkedBlockingQueue<Event>(); s.events = events
#                         if (s.lost) { drop(s); return null }      ... then waits on `events`
# Volatile accesses are sequentially consistent (JLS 17.4.4), so the model interleaves the four
# accesses: A1 write events, A2 read lost; D1 write lost, D2 read events (+ offer).
# VARIANT swap: the attempt reads `lost` BEFORE publishing its queue.
def model_c(swap=False):
    a_ops = ["read_lost", "write_events"] if swap else ["write_events", "read_lost"]
    init = (0, 0, False, False, None, False, False)  # pcA, pcD, events_set, lost, a_saw_lost, d_offered, finished

    def succ(s):
        pa, pd, ev, lost, saw, offered, _ = s
        out = []
        if pa < 2:
            op = a_ops[pa]
            if op == "write_events":
                out.append(("A writes events", (pa + 1, pd, True, lost, saw, offered, False)))
            else:
                out.append((f"A reads lost={lost}", (pa + 1, pd, ev, lost, lost, offered, False)))
        if pd == 0:
            out.append(("D writes lost", (pa, 1, ev, True, saw, offered, False)))
        elif pd == 1:
            out.append((f"D reads events={'Q' if ev else 'null'}", (pa, 2, ev, lost, saw, ev, False)))
        return out

    def bad(s):
        pa, pd, ev, lost, saw, offered, _ = s
        if pa == 2 and pd == 2 and not saw and not offered:
            return "the call waits on a queue that never gets Lost (death missed)"
        return None

    return init, succ, bad


if __name__ == "__main__":
    explore(*model_a(), "I1-33 own result only, ids increasing (real: filter + per-call queue)")
    explore(*model_a(filter_on=True, per_call_queue=False), "I1-33 VARIANT shared queue + id filter, adversarial deliveries (expect COUNTEREXAMPLE)")
    explore(*model_a(filter_on=False, per_call_queue=True), "I1-33 VARIANT per-call queue, no filter, adversarial deliveries (expect COUNTEREXAMPLE)")
    explore(*model_a(filter_on=False, per_call_queue=False), "I1-33 VARIANT shared queue, no filter (expect COUNTEREXAMPLE)")
    explore(*model_b(), "I1-34 own cancel never overwritten while the request runs (kill works)")
    explore(*model_b(kill_works=False), "I1-34 VARIANT kill fails (expect COUNTEREXAMPLE)")
    explore(*model_c(), "I1-35 death never missed (real order)")
    explore(*model_c(swap=True), "I1-35 VARIANT read lost before publishing the queue (expect COUNTEREXAMPLE)")

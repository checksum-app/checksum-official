"""Bounded exhaustive checker for ledger protocol v1.0 (uses ledger_sim.py).

Part A  every delivery order of each small scenario: convergence, zero-sum, sticky proofs,
        storage bound, and an independent ORACLE: a key gets a fork proof exactly when the
        replica holds two incomparable signed states of that key (brute force, no pruning).
Part B  every attack a member can mount on the objection lock with up to two entries, any
        claimed history (any downward-closed subset of what exists), either of their keys,
        three payloads. Checks: the victim is never charged; and the equivocation outcome
        equals the outcome of the same entries made by honest extra devices.
Part C  every subset of a scenario's messages: oracle == replica, and the minimal evidence sets.
"""
import itertools, random, sys, time
from collections import Counter
import ledger_sim as L
from ledger_sim import DEV, exp, pay, resign

for n in ("bala3", "bala4"): DEV[n] = L.Device(n)
L.LOCK = True

# ---------------- helpers ----------------
def mk(r, dev, type_, obj, data, seen=None):
    """Make an entry on replica r; seen=None -> everything r has (honest), else a claimed history."""
    e = r.make(DEV[dev], type_, obj, data)
    if seen is not None:
        hist = set(seen).union(*(r.anc[i] for i in seen))
        e["seen"] = sorted(seen)
        e["prev"] = sorted(r.heads({i for i in hist if r.store[i]["obj"] == obj}))
        resign(e, dev)
    return e

def ack(r, dev):
    return r.make_ack(DEV[dev])

def setup(devices=()):
    r = L.new_replica(); out = []
    for p in ("bala", "chirag"):
        e = mk(r, "asha", "ADD_MEMBER", "m-" + p, {"member": p, "key": DEV[p].pk}); r.receive(e); out.append(e)
    for owner, d in devices:
        e = mk(r, owner, "ADD_DEVICE", "d-" + d, {"member": owner, "key": DEV[d].pk})
        assert r.receive(e) == "stored"; out.append(e)
    return r, out

def victim_safe(r):
    """Objection safety at THIS moment: if asha's VOID of 'fake' is here, asha is not charged."""
    if any(r.store[i]["type"] == "VOID" for i in r.objs.get("fake", ())):
        assert r.state()["net"]["asha"] == 0, "victim charged after her VOID arrived"

def deliver(msgs, oracle_check=True, each=None):
    r = L.new_replica(); seen_forks = set()
    for kind, m in msgs:
        r.receive(m) if kind == "e" else r.receive_ack(m)
        if each: each(r)
        f = set(r.proofs)
        assert seen_forks <= f, "proof disappeared"            # sticky
        seen_forks = f
    # rule (v1.0): every sync session re-sends the sender's kept checkpoints after its entries.
    # Model the next session: checkpoints refused earlier (key not yet known) arrive again.
    for kind, m in msgs:
        if kind == "a": r.receive_ack(m)
    if oracle_check: assert oracle(r, msgs) == set(r.proofs), "oracle disagrees with replica"
    for k in {m["author"] for _, m in msgs}:
        kept, pend, wit = r.ack_load(k)
        assert kept <= 1 and pend <= L.ACK_PENDING and wit <= 2, "storage bound"
    return r

def oracle(r, msgs):
    """Keys that have two incomparable signed states among what was delivered (no pruning)."""
    states = {}
    for kind, m in msgs:
        if kind == "e" and m["id"] in r.store: states.setdefault(m["author"], []).append(r.c_entry(m["id"]))
        if kind == "a" and r.ready(m) and m["author"] in r.members(r.store):
            states.setdefault(m["author"], []).append(r.c_ack(m))
    return {k for k, cs in states.items() if any(not (a <= b or b <= a) for a, b in itertools.combinations(cs, 2))}

def name_of(r, keys): return sorted({r.members(r.store).get(k, k[:8]) for k in keys})

# ---------------- scenarios (each returns messages + what must hold) ----------------
def sc_honest():
    r, out = setup(); A = L.new_replica(); B = L.new_replica()
    for e in out: A.receive(e); B.receive(e)
    x = mk(B, "bala", "EXPENSE", "dinner", exp(1500)); A.receive(x); B.receive(x)
    c1 = mk(B, "bala", "CORRECT", "dinner", exp(1200)); B.receive(c1)
    c2 = mk(A, "asha", "CORRECT", "dinner", exp(1400)); A.receive(c2)   # concurrent with c1
    a1 = ack(A, "asha"); p = mk(A, "asha", "PAY", "p1", pay(500)); A.receive(p)
    B.receive(c2); a2 = ack(B, "bala")
    return [("e", e) for e in out + [x, c1, c2, p]] + [("a", a1), ("a", a2)], set(), None

def sc_coverup():
    r, out = setup(); x = mk(r, "bala", "EXPENSE", "dinner", exp(1500)); r.receive(x); old = sorted(r.heads(r.store))
    c = mk(r, "bala", "CORRECT", "dinner", exp(1200)); r.receive(c); a1 = ack(r, "asha")
    b = mk(r, "asha", "CORRECT", "dinner", exp(100), seen=old); r.receive(b); a2 = ack(r, "asha")
    return [("e", e) for e in out + [x, c, b]] + [("a", a1), ("a", a2)], {"asha"}, None

def sc_fork():
    r, out = setup(); x = mk(r, "bala", "EXPENSE", "dinner", exp(1500)); r.receive(x); old = sorted(r.heads(r.store))
    c1 = mk(r, "asha", "CORRECT", "dinner", exp(900)); r.receive(c1)
    c2 = mk(r, "asha", "CORRECT", "dinner", exp(800), seen=old); r.receive(c2)
    return [("e", e) for e in out + [x, c1, c2]], {"asha"}, lambda s: s["conflicts"] == ["dinner"]

def sc_objection():
    r, out = setup(); x = mk(r, "bala", "EXPENSE", "fake", exp(1500)); r.receive(x); old = sorted(r.heads(r.store))
    v = mk(r, "asha", "VOID", "fake", {}); r.receive(v)
    c = mk(r, "bala", "CORRECT", "fake", exp(1700), seen=old); r.receive(c)          # concurrent / backdated
    return [("e", e) for e in out + [x, v, c]], set(), lambda s: s["net"]["asha"] == 0 and s["conflicts"] == ["fake"]

def sc_two_devices():
    r, out = setup([("asha", "asha2")]); x = mk(r, "bala", "EXPENSE", "dinner", exp(1500)); r.receive(x)
    old = sorted(r.heads(r.store))
    c1 = mk(r, "asha", "CORRECT", "dinner", exp(900)); r.receive(c1); a1 = ack(r, "asha")
    c2 = mk(r, "asha2", "CORRECT", "dinner", exp(800), seen=old); r.receive(c2)
    return [("e", e) for e in out + [x, c1, c2]] + [("a", a1)], set(), lambda s: s["conflicts"] == ["dinner"]

def sc_backdated_device():
    r, out = setup(); x = mk(r, "bala", "EXPENSE", "dinner", exp(1500)); r.receive(x); old = sorted(r.heads(r.store))
    c = mk(r, "bala", "CORRECT", "dinner", exp(1200)); r.receive(c); a1 = ack(r, "asha")
    d = mk(r, "asha", "ADD_DEVICE", "d-asha2", {"member": "asha", "key": DEV["asha2"].pk}, seen=old); r.receive(d)
    b = mk(r, "asha2", "CORRECT", "dinner", exp(100), seen=[d["id"]]); r.receive(b)
    return [("e", e) for e in out + [x, c, d, b]] + [("a", a1)], {"asha"}, None

SCENARIOS = dict(honest=sc_honest, coverup=sc_coverup, fork=sc_fork, objection=sc_objection,
                 two_devices=sc_two_devices, backdated_device=sc_backdated_device)

# ---------------- Part A ----------------
def part_a(samples=3000):
    rows = []
    for name, build in SCENARIOS.items():
        msgs, want, pred = build()
        setup_msgs = [m for m in msgs if m[0] == "e" and m[1]["type"] in L.MEMBERSHIP]
        rest = [m for m in msgs if m not in setup_msgs]
        if len(msgs) <= 7: orders = itertools.permutations(msgs); how = "all orders"
        else:
            orders = itertools.chain((setup_msgs + list(p) for p in itertools.permutations(rest)),
                                     (random.Random(i).sample(msgs, len(msgs)) for i in range(samples)))
            how = f"all orders of the {len(rest)} non-setup msgs + {samples} fully random"
        states = set(); n = 0
        for o in orders:
            r = deliver(list(o), each=victim_safe if name == "objection" else None); s = r.state(); n += 1
            assert sum(s["net"].values()) == 0
            assert set(s["forks"]) == want, (name, s["forks"])
            if pred: assert pred(s), (name, s)
            states.add(repr(s))
        assert len(states) == 1, f"{name}: {len(states)} different final states"
        rows.append((name, len(msgs), n, how))
        print(f"A  {name:17s} {len(msgs)} msgs, {n:6d} orders ({how}): one final state, oracle==replica, "
              f"proofs={sorted(want) or 'none'}")
    return rows

# ---------------- Part B ----------------
def ideals(r, ids, base):
    """All downward-closed subsets of ids that contain base."""
    ids = sorted(ids); out = []
    for k in range(len(ids) + 1):
        for sub in itertools.combinations(ids, k):
            s = set(sub) | base
            if all(r.anc[i] <= s for i in s): out.append(frozenset(s))
    return sorted(set(out), key=lambda s: (len(s), sorted(s)))

def rekey(entries, mapping, r):
    """Re-sign entries with other keys of the same person, rewriting ids in seen/prev (topological order)."""
    idmap, out = {}, []
    for e in entries:
        e2 = dict(e); e2["author"] = DEV[mapping[e["id"]]].pk
        e2["seen"] = sorted(idmap.get(i, i) for i in e["seen"]); e2["prev"] = sorted(idmap.get(i, i) for i in e["prev"])
        e2["id"] = L.hid(e2); e2["sig"] = DEV[mapping[e["id"]]].sign(e2["id"])
        idmap[e["id"]] = e2["id"]; out.append(e2)
    return out

def part_b():
    devs = [("bala", "bala2"), ("bala", "bala3"), ("bala", "bala4")]
    r, out = setup(devs)
    x = mk(r, "bala", "EXPENSE", "fake", exp(1500)); r.receive(x)
    v = mk(r, "asha", "VOID", "fake", {}); r.receive(v)
    av = ack(r, "bala")                                   # attacker's device signed a checkpoint covering the VOID
    honest = out + [x, v]
    base = {e["id"] for e in out}
    hist1 = ideals(r, [x["id"], v["id"]], base)
    payloads = [exp(1500), exp(1), exp(1500, "bala", "chirag")]
    stats = Counter(); n = 0
    def run(attack):
        msgs = [("e", e) for e in honest + attack] + [("a", av)]
        for o in (msgs[::-1], random.Random(len(stats)).sample(msgs, len(msgs))):   # other orders, every prefix
            deliver(o, each=victim_safe)
        rr = deliver(msgs, each=victim_safe); s = rr.state()
        stored = [e for e in attack if e["id"] in rr.store]
        assert s["net"]["asha"] == 0, ("VICTIM CHARGED", s)
        assert sum(s["net"].values()) == 0
        # equivocation vs honest extra devices: give each stored attack entry its own fresh device
        if stored:
            fresh = rekey(stored, {e["id"]: d for e, d in zip(stored, ["bala3", "bala4"])}, rr)
            rh = deliver([("e", e) for e in honest + fresh] + [("a", av)])
            sh = rh.state()
            strip = lambda q: {k: w for k, w in q.items() if k != "forks"}
            assert len(rh.store) == len(rr.store), "honest counterpart lost entries"
            assert not sh["forks"], ("honest counterpart has a proof", sh)
            assert strip(sh) == strip(s), ("equivocation gained something", s, sh)
        tag = ("stored" if stored else "rejected") + ("+conflict" if s["conflicts"] else "") + \
              ("+PROOF" if s["forks"] else "")
        stats[(len(attack), tag)] += 1
    for h1 in hist1:
        for d1 in ("bala", "bala2"):
            for p1 in payloads:
                a1 = mk(r, d1, "CORRECT", "fake", p1, seen=sorted(h1)); n += 1; run([a1])
                # second entry: any history that is downward closed over honest + a1
                tmp = L.new_replica()
                for e in honest: tmp.receive(e)
                ok1 = tmp.receive(a1) == "stored"
                pool = [x["id"], v["id"]] + ([a1["id"]] if ok1 else [])
                for h2 in ideals(tmp, pool, base):
                    for d2 in ("bala", "bala2"):
                        for p2 in payloads:
                            a2 = mk(tmp, d2, "CORRECT", "fake", p2, seen=sorted(h2)); n += 1; run([a1, a2])
    print(f"B  {n} attacks (1-2 entries, {len(hist1)} claimed histories for the first, 2 keys, 3 payloads):")
    for (k, tag), c in sorted(stats.items()): print(f"     {k} entr{'y' if k == 1 else 'ies'}: {tag:28s} {c}")
    print("   victim charged: 0 | zero-sum: all | equivocation outcome == honest-extra-device outcome: all")
    return n, stats

# ---------------- Part C ----------------
def part_c():
    for name in ("coverup", "backdated_device", "fork", "two_devices"):
        msgs, want, _ = SCENARIOS[name]()
        label = lambda m: (m[1]["type"] if m[0] == "e" else "CHECKPOINT") + "/" + \
            {DEV[d].pk: d for d in DEV}.get(m[1]["author"], "?")
        idx = range(len(msgs)); hits = []
        for k in range(len(msgs) + 1):
            for sub in itertools.combinations(idx, k):
                r = deliver([msgs[i] for i in sub])       # oracle == replica asserted inside
                if r.proofs and not any(set(h) <= set(sub) for h in hits): hits.append(sub)
        print(f"C  {name}: {2 ** len(msgs)} subsets checked; minimal evidence sets:")
        for h in hits:
            core = [label(msgs[i]) for i in h if not (msgs[i][0] == "e" and msgs[i][1]["type"] in L.MEMBERSHIP
                                                       and msgs[i][1]["obj"].startswith("m-"))]
            print("     ", ", ".join(core))
        if not hits: print("      none (no proof possible)")

if __name__ == "__main__":
    t = time.time()
    part_a(int(sys.argv[1]) if len(sys.argv) > 1 else 3000)
    part_b()
    part_c()
    print(f"done in {time.time() - t:.0f}s")
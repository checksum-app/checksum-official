"""Simulator for shared ledger protocol v1.5 (v1.1: scoped AI agent keys; v1.2: optional note;
v1.3: member removal and a notes board; v1.4: ghost members; v1.5: itemised and dated expenses).

Real primitives: Ed25519 signatures (cryptography) and canonical CBOR (cbor2,
canonical=True; for the short text keys used here this matches RFC 8949 core
deterministic encoding). Run with --vectors to write test vectors for the Rust port.

Rules simulated: one signing key per device (author = device public key; a person
is bound to one key by ADD_MEMBER). Signed sync checkpoints ("ACKs") live outside
the history and never change balances. Per key a device keeps at most ONE maximal
checkpoint, the two witnesses of the first fork proof, and ACK_PENDING unready ones.
v1.0: several devices per person (ADD_DEVICE, signed by one of that person's devices) and the
OBJECTION LOCK: once person X has voided an object, only X can make it name X again.
v1.2: EXPENSE/CORRECT/PAY/CORRECT_PAY may carry an optional "note" (1..NOTE_MAX chars, e.g.
"Dinner at Toit"). It is part of the signed data, so a concurrent note-only edit conflicts like
any other edit, but duplicate-payment flagging compares only (from, to, amount).
v1.3: REMOVE_MEMBER (creator only, never the creator): from an entry's own history on, the
removed person can author nothing, and no new EXPENSE may name them; a CORRECT may keep them
only where the expense already involved them. Payments with them stay allowed, so existing
debts can still be settled and nothing is lost. Name stays reserved (no re-add by name).
LIMIT: like any history-based rule, a removed person's device can backdate (claim not to have
seen the removal); those entries are accepted on every replica alike and stay voidable.
NOTE / VOID_NOTE: a shared notes board. Any current member posts; only the author (person)
may void it. Notes never touch balances and are never reported as conflicts.
v1.4: GHOSTS. ADD_GHOST (creator only) adds a person with no key, e.g. someone without the app,
or everyone in a solo group. Ghost names are reserved like member names. Anyone may charge or
pay a ghost; the creator SPEAKS FOR unassigned ghosts (counts as involved wherever a ghost is,
for CORRECT/VOID and for PAY/CORRECT_PAY/VOID_PAY). ASSIGN_GHOST (creator only, once per ghost)
hands a ghost to a real, not-removed member: balances fold the ghost's history into that member,
the member now speaks for it, and no new EXPENSE/PAY may name the ghost (a CORRECT may keep it
where the object already did). Concurrent assignments of one ghost (only a forked creator key
can make them) resolve to the smallest entry id, so every replica agrees.
CLAIM: ADD_MEMBER may use an unassigned ghost's name. The new member IS that ghost (assigned to
itself): the history already names them, so nothing folds; they speak for it from then on, and
the name stays usable in new entries. It's how a friend without the app later joins as themself.
v1.5: ITEMS. EXPENSE/CORRECT may carry an optional "items": 1..ITEMS_MAX sub-items, each
[label, side] with label 1..ITEM_LABEL_MAX chars and side shaped like owed_by (sorted unique
names, positive amounts). The items must add up to owed_by exactly, person by person, so the
breakdown is checkable and balances still read only paid_by/owed_by. Items are signed data:
concurrent edits that differ only in items conflict, like a note. Pre-v1.5 replicas reject them.
v1.5: DATE. EXPENSE/CORRECT may carry an optional "date": the day the spending happened, as
"YYYY-MM-DD" (a real calendar day), when it isn't the day the entry is made. It is a label only:
balances, ordering and conflict rules never read it; the entry's own signed "time" stays the
record of when it was added, and apps must show both. It can't be in the future: no later than
the entry's UTC day + 1 (slack for time zones ahead of UTC); and no earlier than DATE_FLOOR. The
check reads only the entry itself, so editing an old dated expense years later still works; how
far back a NEW expense may be dated is the app's choice (a window in its date picker).
Pre-v1.5 replicas reject it.
Not simulated: UPI reference, covers[], waiting-queue expiry."""
import functools, hashlib, json, random, sys
from collections import defaultdict
import cbor2
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey
from cryptography.exceptions import InvalidSignature

MAX = 10**12
NOTE_MAX = 200                               # v1.2: max characters (code points) in an optional note
PER_AUTHOR, GLOBAL = 10_000, 50_000          # waiting-queue caps for entries
ACK_PENDING = 8                              # unready checkpoints kept per key (new ones dropped when full)
FIELDS = ("group", "author", "seen", "prev", "type", "obj", "data", "time")
ACK_FIELDS = ("group", "author", "heads")
EXP, PAY = ("EXPENSE", "CORRECT", "VOID"), ("PAY", "CORRECT_PAY", "VOID_PAY")
MEMBERSHIP = ("ADD_MEMBER", "ADD_DEVICE", "ADD_AGENT")
NOTES = ("NOTE", "VOID_NOTE")                # v1.3
GHOSTS = ("ADD_GHOST", "ASSIGN_GHOST")       # v1.4
NOTE_TEXT_MAX = 1000                         # v1.3: max characters in a NOTE
ITEMS_MAX = 100                              # v1.5: max sub-items in one expense
ITEM_LABEL_MAX = 80                          # v1.5: max characters in a sub-item's label
DATE_FLOOR = "2000-01-01"                    # v1.5: earliest day an expense may be dated
DAY_MS = 86_400_000
LOCK = True                                  # objection lock (False only to show the v0.9 edit war)

def canon(x): return cbor2.dumps(x, canonical=True)
def h(x): return hashlib.sha256(canon(x)).hexdigest()
def hid(e): return h({k: e[k] for k in FIELDS})
def ack_id(a): return h({k: a[k] for k in ACK_FIELDS})
def amt(a): return type(a) is int and 0 < a <= MAX
def gid(creator_pk): return h(["group", creator_pk, "nonce-1"])
def note_ok(d): return "note" not in d or (type(d["note"]) is str and 0 < len(d["note"]) <= NOTE_MAX)
def side_ok(side):
    """A list of [name, amount] pairs: non-empty, names sorted and unique, amounts in range."""
    if type(side) is not list or not side: return False
    if not all(type(x) is list and len(x) == 2 and type(x[0]) is str for x in side): return False
    who = [p for p, _ in side]
    return who == sorted(set(who)) and all(amt(a) for _, a in side)

def items_ok(d):
    """v1.5: optional sub-items; together they must be exactly owed_by, person by person."""
    if "items" not in d: return True
    items = d["items"]
    if type(items) is not list or not 0 < len(items) <= ITEMS_MAX: return False
    total = defaultdict(int)
    for it in items:
        if type(it) is not list or len(it) != 2: return False
        label, side = it
        if type(label) is not str or not 0 < len(label) <= ITEM_LABEL_MAX or not side_ok(side): return False
        for p, a in side: total[p] += a
    return dict(total) == {p: a for p, a in d["owed_by"]}

def day_number(text):
    """v1.5: "YYYY-MM-DD" -> days since 1970-01-01, or None. Exactly that shape, a real day."""
    if type(text) is not str or len(text) != 10 or text[4] != "-" or text[7] != "-": return None
    y, m, d = text[:4], text[5:7], text[8:]
    if not all(c in "0123456789" for c in y + m + d): return None
    y, m, d = int(y), int(m), int(d)
    if not (1 <= m <= 12 and 1 <= d <= 31): return None
    leap = y % 4 == 0 and (y % 100 != 0 or y % 400 == 0)
    if d > [31, 29 if leap else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][m - 1]: return None
    # days from civil (Howard Hinnant), exact for the proleptic Gregorian calendar
    y -= m <= 2; era = y // 400; yoe = y - era * 400
    doy = (153 * (m + (-3 if m > 2 else 9)) + 2) // 5 + d - 1
    return era * 146097 + yoe * 365 + yoe // 4 - yoe // 100 + doy - 719468

def date_ok(e):
    """v1.5: optional "date", a real day from DATE_FLOOR to the entry's UTC day + 1."""
    d = e["data"]
    if "date" not in d: return True
    n = day_number(d["date"])
    if n is None or type(e["time"]) is not int: return False
    today = e["time"] // DAY_MS                   # floor division, also for times before 1970
    return day_number(DATE_FLOOR) <= n <= today + 1

def hex64(x): return type(x) is str and len(x) == 64 and all(c in "0123456789abcdef" for c in x)

@functools.lru_cache(maxsize=None)              # pure function; cache only speeds up the explorer
def verify(pk, msg, sig):
    try:
        Ed25519PublicKey.from_public_bytes(bytes.fromhex(pk)).verify(bytes.fromhex(sig), bytes.fromhex(msg))
        return True
    except (InvalidSignature, ValueError, TypeError):
        return False

class Device:
    """One device = one key. Ed25519 is deterministic, so seeds give stable test vectors."""
    def __init__(self, name, seed=None):
        self.name = name
        self.sk = Ed25519PrivateKey.from_private_bytes(hashlib.sha256((seed or "seed-" + name).encode()).digest())
        self.pk = self.sk.public_key().public_bytes_raw().hex()
    def sign(self, i): return self.sk.sign(bytes.fromhex(i)).hex()

def sorted_unique(xs): return type(xs) is list and xs == sorted(set(xs))

def shape_ok(e):
    t, d = e["type"], e["data"]
    if not hex64(e["author"]) or type(d) is not dict or type(e["obj"]) is not str: return False
    for k in ("seen", "prev"):
        if not sorted_unique(e[k]) or not all(hex64(x) for x in e[k]): return False
    if t == "ADD_AGENT": return set(d) == {"member", "key", "cap"} and type(d["member"]) is str and hex64(d["key"]) and amt(d["cap"])
    if t in MEMBERSHIP: return set(d) == {"member", "key"} and type(d["member"]) is str and hex64(d["key"])
    if t in ("VOID", "VOID_PAY", "VOID_NOTE"): return d == {}
    if t == "REMOVE_MEMBER": return set(d) == {"member"} and type(d["member"]) is str
    if t == "ADD_GHOST": return set(d) == {"member"} and type(d["member"]) is str
    if t == "ASSIGN_GHOST": return set(d) == {"member", "to"} and type(d["member"]) is str and type(d["to"]) is str
    if t == "NOTE": return set(d) == {"text"} and type(d["text"]) is str and 0 < len(d["text"]) <= NOTE_TEXT_MAX
    if t in ("EXPENSE", "CORRECT"):
        if set(d) - {"note", "items", "date"} != {"paid_by", "owed_by"} or not note_ok(d) or not date_ok(e): return False
        for side in (d["paid_by"], d["owed_by"]):
            if type(side) is not list or not side: return False
            who = [p for p, _ in side]
            if who != sorted(set(who)) or not all(amt(a) for _, a in side): return False
        a, b = (sum(v for _, v in d[k]) for k in ("paid_by", "owed_by"))
        return a == b and a <= MAX and items_ok(d)
    if t in ("PAY", "CORRECT_PAY"):
        return set(d) - {"note"} == {"from", "to", "amount"} and note_ok(d) and d["from"] != d["to"] and amt(d["amount"])
    return False

def names_in(e):
    d = e["data"]
    if e["type"] in ("EXPENSE", "CORRECT"): return {p for side in (d["paid_by"], d["owed_by"]) for p, _ in side}
    if e["type"] in ("PAY", "CORRECT_PAY"): return {d["from"], d["to"]}
    return set()

class Replica:
    def __init__(self, creator_pk, creator_name):
        self.creator, self.cname, self.group = creator_pk, creator_name, gid(creator_pk)
        self.store, self.anc, self.objs = {}, {}, defaultdict(set)
        self.by_author = defaultdict(set)              # key -> entry ids
        self.waiting = {}
        self.acks = {}                                 # kept, ready checkpoints: id -> ack
        self.pending = defaultdict(dict)               # key -> {id: ack} with unknown heads
        self.proofs = {}                               # key -> (witness, witness), first proof only

    # ---------- history ----------
    def heads(self, ids):
        ids = set(ids)
        return {i for i in ids if not any(i in self.anc[j] for j in ids)}

    def members(self, ids):
        m = {self.creator: self.cname}
        for i in sorted(ids):                    # smallest id wins if two claim one key at once
            e = self.store[i]
            if e["type"] in MEMBERSHIP: m.setdefault(e["data"]["key"], e["data"]["member"])
        return m

    def agents(self, ids):
        """AI agent keys -> spending cap (paise), as registered by their owner."""
        return {self.store[i]["data"]["key"]: self.store[i]["data"]["cap"]
                for i in sorted(ids, reverse=True) if self.store[i]["type"] == "ADD_AGENT"}

    def removed(self, ids):
        """v1.3: people removed by the creator, as seen from this history."""
        return {self.store[i]["data"]["member"] for i in ids if self.store[i]["type"] == "REMOVE_MEMBER"}

    def ghosts(self, ids):
        """v1.4: ghost name -> the member it was assigned to (None while unassigned)."""
        g, order = {}, sorted(ids)
        for i in order:
            if self.store[i]["type"] == "ADD_GHOST": g.setdefault(self.store[i]["data"]["member"], None)
        for i in order:                          # smallest id wins if a forked key assigned twice
            t, d = self.store[i]["type"], self.store[i]["data"]
            if t == "ASSIGN_GHOST" and d["member"] in g and g[d["member"]] is None:
                g[d["member"]] = d["to"]
            elif t == "ADD_MEMBER" and d["member"] in g and g[d["member"]] is None:
                g[d["member"]] = d["member"]     # claimed: someone joined under the ghost's name
        return g

    def speaks(self, who, gh):
        """v1.4: the names a person acts for: their own, ghosts assigned to them, and (for the
        creator) every ghost not yet assigned."""
        return {who} | {n for n, to in gh.items() if to == who or (to is None and who == self.cname)}

    def involved(self, i):
        e = self.store[i]
        if e["type"] == "VOID": return set().union(*(self.involved(p) for p in e["prev"]))
        return names_in(e)

    def allowed(self, e, anc):
        t, a, obj = e["type"], e["author"], e["obj"]
        mem = self.members(anc)
        if a not in mem: return False
        who = mem[a]
        gone = self.removed(anc)
        if who in gone: return False                      # v1.3: removed people write nothing
        gh = self.ghosts(anc)
        assigned = {n for n, to in gh.items() if to is not None and to != n}   # claimed names stay in use
        acts = self.speaks(who, gh)
        if not names_in(e) <= set(mem.values()) | set(gh): return False
        if sorted(self.heads(self.objs.get(obj, set()) & anc)) != e["prev"]: return False
        old = [self.store[p] for p in e["prev"]]
        ag = self.agents(anc)
        if a in ag:
            # AI agent key (v1.1): may only CREATE an expense its owner paid, or a payment its
            # owner is party to, up to the cap. Never corrects, voids, or adds keys.
            if t == "EXPENSE":
                d = e["data"]
                return not old and who in {p for p, _ in d["paid_by"]} and sum(v for _, v in d["paid_by"]) <= ag[a] \
                    and not names_in(e) & (gone | assigned)
            if t == "PAY":
                return not old and who in (e["data"]["from"], e["data"]["to"]) and e["data"]["amount"] <= ag[a] \
                    and not names_in(e) & assigned
            return False
        if t == "ADD_AGENT":                     # a person registers their own AI agent
            return not old and who == e["data"]["member"] and e["data"]["key"] not in mem
        if t == "ADD_MEMBER":
            d = e["data"]
            return a == self.creator and not old and d["key"] not in mem and d["member"] not in mem.values() \
                and gh.get(d["member"], None) is None    # a fresh name, or an unassigned ghost's (claims it)
        if t == "ADD_DEVICE":                    # a person adds their own new device
            return not old and who == e["data"]["member"] and e["data"]["key"] not in mem
        if t == "REMOVE_MEMBER":                 # v1.3: the creator removes someone else
            m = e["data"]["member"]
            return a == self.creator and not old and m in mem.values() and m != self.cname and m not in gone
        if t == "ADD_GHOST":                     # v1.4: the creator adds someone without a key
            m = e["data"]["member"]
            return a == self.creator and not old and m not in mem.values() and m not in gh
        if t == "ASSIGN_GHOST":                  # v1.4: ...and later hands them to a real member
            d = e["data"]
            return a == self.creator and not old and d["member"] in gh and gh[d["member"]] is None \
                and d["to"] in mem.values() and d["to"] not in gone
        if t == "NOTE": return not old
        if t == "VOID_NOTE":                     # only the note's author takes it down
            if not old or any(o["type"] not in NOTES for o in old): return False
            o = old[0]
            while o["type"] != "NOTE": o = self.store[o["prev"][0]]
            return mem.get(o["author"]) == who
        if LOCK and t in ("CORRECT", "CORRECT_PAY"):
            # objection lock: a VOID by X anywhere in this object's history (as this entry saw it)
            # means only X may name X again. Checked on the entry's own history -> deterministic.
            for v in self.objs[obj] & anc:
                ve = self.store[v]
                if ve["type"] in ("VOID", "VOID_PAY"):
                    x = mem[ve["author"]]
                    if x != who and x in names_in(e): return False
        if t == "EXPENSE": return not old and not names_in(e) & (gone | assigned)
        if t in ("CORRECT", "VOID"):
            inv = set().union(*(self.involved(p) for p in e["prev"])) if old else set()
            return bool(old) and all(o["type"] in EXP for o in old) and bool(acts & inv) \
                and names_in(e) & (gone | assigned) <= inv
        if t == "PAY": return not old and bool(acts & {e["data"]["from"], e["data"]["to"]}) and not names_in(e) & assigned
        if not old or any(o["type"] not in PAY for o in old): return False
        o = old[0]
        while o["type"] != "PAY": o = self.store[o["prev"][0]]
        pair = (o["data"]["from"], o["data"]["to"])
        if t == "CORRECT_PAY" and (e["data"]["from"], e["data"]["to"]) != pair: return False
        return bool(acts & set(pair))

    def receive(self, e):
        result = self._one(e)
        progress = result == "stored"
        stored_any = progress
        while progress:
            progress = False
            for i, w in list(self.waiting.items()):
                del self.waiting[i]
                if self._one(w) == "stored": progress = stored_any = True
        if stored_any: self._retry_acks()
        return result

    def _one(self, e):
        i = e.get("id")
        if i in self.store: return "known"
        try:
            ok = e["group"] == self.group and shape_ok(e) and hid(e) == i and verify(e["author"], i, e["sig"])
        except (KeyError, TypeError, ValueError):
            ok = False
        if not ok: return "rejected"
        if any(p not in self.store for p in e["seen"] + e["prev"]):
            mine = sum(w["author"] == e["author"] for w in self.waiting.values())
            if mine < PER_AUTHOR and len(self.waiting) < GLOBAL: self.waiting[i] = e
            return "waiting"
        anc = set()
        for p in e["seen"]: anc |= self.anc[p] | {p}
        if not set(e["prev"]) <= anc or not self.allowed(e, anc): return "rejected"
        self.store[i], self.anc[i] = e, anc
        self.objs[e["obj"]].add(i)
        self.by_author[e["author"]].add(i)
        self._check_entry(i)
        return "stored"

    def make(self, dev, type_, obj, data, time=0):
        e = dict(group=self.group, author=dev.pk, seen=sorted(self.heads(self.store)),
                 prev=sorted(self.heads(self.objs.get(obj, set()))), type=type_,
                 obj=obj, data=data, time=time)
        e["id"] = hid(e); e["sig"] = dev.sign(e["id"])
        return e

    # ---------- checkpoints and fork proofs ----------
    # A SIGNED STATE of a key is an entry's history (entry + ancestors) or a checkpoint's
    # closure (heads + ancestors). One sequential device never forgets, so all its signed
    # states must be comparable. Two incomparable ones prove the key forked or backdated.
    def ready(self, a): return all(x in self.store for x in a["heads"])
    def c_entry(self, i): return self.anc[i] | {i}
    def c_ack(self, a):
        cl = set()
        for x in a["heads"]: cl |= self.anc[x] | {x}
        return cl
    @staticmethod
    def comparable(c1, c2): return c1 <= c2 or c2 <= c1

    def _record(self, key, w1, w2):
        if key not in self.proofs: self.proofs[key] = (w1, w2)    # witnesses kept for good

    def _check_entry(self, i):
        key = self.store[i]["author"]
        if key in self.proofs: return
        c = self.c_entry(i)
        for j in self.by_author[key]:
            if j != i and not self.comparable(c, self.c_entry(j)):
                return self._record(key, ("entry", i), ("entry", j))
        for a in self.acks.values():
            if a["author"] == key and not self.comparable(c, self.c_ack(a)):
                return self._record(key, ("entry", i), ("ack", a))

    def make_ack(self, dev):
        a = dict(group=self.group, author=dev.pk, heads=sorted(self.heads(self.store)))
        a["id"] = ack_id(a); a["sig"] = dev.sign(a["id"])
        return a

    def receive_ack(self, a, naive=False):
        try:
            ok = a["group"] == self.group and hex64(a["author"]) and sorted_unique(a["heads"]) \
                 and all(hex64(x) for x in a["heads"]) and ack_id(a) == a["id"] \
                 and verify(a["author"], a["id"], a["sig"])
        except (KeyError, TypeError, ValueError):
            ok = False
        if not ok: return "rejected"
        key = a["author"]
        if key not in self.members(self.store): return "rejected"   # unknown key gets no slot; sender retries
        if a["id"] in self.acks or a["id"] in self.pending[key]: return "known"
        if not self.ready(a):
            if len(self.pending[key]) >= ACK_PENDING: return "dropped"
            self.pending[key][a["id"]] = a
            return "pending"
        return self._place(a, naive)

    def _retry_acks(self):
        for key, p in list(self.pending.items()):
            for i, a in list(p.items()):
                if self.ready(a):
                    del p[i]; self._place(a, False)

    def _place(self, a, naive=False):
        key, c = a["author"], self.c_ack(a)
        mine = {b["id"]: self.c_ack(b) for b in self.acks.values() if b["author"] == key}
        if naive and any(c <= cb for cb in mine.values()):
            return "dropped"                       # UNSAFE: dropped before being checked
        # 1. check the new checkpoint against everything this key has signed
        if key not in self.proofs:
            for j in self.by_author[key]:
                if not self.comparable(c, self.c_entry(j)):
                    self._record(key, ("ack", a), ("entry", j)); break
            else:
                for bid, cb in mine.items():
                    if not self.comparable(c, cb):
                        self._record(key, ("ack", a), ("ack", self.acks[bid])); break
        # 2. keep only the maximal checkpoint; anything it dominates has already been checked
        if any(c <= cb for cb in mine.values()): return "dominated"
        for bid, cb in mine.items():
            if cb <= c or key in self.proofs: del self.acks[bid]
        self.acks[a["id"]] = a
        return "stored"

    def forks(self):
        names = self.members(self.store)
        return sorted({names.get(k, k[:8]) for k in self.proofs})

    def ack_load(self, key):
        """Checkpoint storage for one key: kept + pending + proof witnesses that are checkpoints."""
        kept = sum(a["author"] == key for a in self.acks.values())
        wit = sum(w[0] == "ack" for w in self.proofs.get(key, ()))
        return kept, len(self.pending[key]), wit

    # ---------- balances ----------
    def state(self):
        mem = self.members(self.store)
        gh = self.ghosts(self.store)
        def own(p): return gh.get(p) or p        # v1.4: an assigned ghost's money is its member's
        net = defaultdict(int, {n: 0 for n in mem.values()})
        net.update({n: 0 for n, to in gh.items() if to is None})
        conflicts, pays = [], []
        for obj, ids in self.objs.items():
            es = [self.store[x] for x in sorted(self.heads(ids))]
            t = es[0]["type"]
            if t in MEMBERSHIP or t in NOTES or t in GHOSTS or t == "REMOVE_MEMBER": continue
            if len({canon([x["type"], x["data"]]) for x in es}) > 1:
                conflicts.append(obj); continue
            d = es[0]["data"]
            if t in ("VOID", "VOID_PAY"): continue
            if t in EXP:
                for p, v in d["paid_by"]: net[own(p)] += v
                for p, v in d["owed_by"]: net[own(p)] -= v
            else:
                net[own(d["from"])] += d["amount"]; net[own(d["to"])] -= d["amount"]
                originals = [x for x in ids if self.store[x]["type"] == "PAY"]
                pays.append((obj, min(originals), d))
        dups = []
        for n, (o1, i1, d1) in enumerate(pays):
            for o2, i2, d2 in pays[n + 1:]:
                same = all(d1[k] == d2[k] for k in ("from", "to", "amount"))   # v1.2: note ignored
                if same and i1 not in self.anc[i2] and i2 not in self.anc[i1]:
                    dups.append(sorted([o1, o2]))
        return dict(net=dict(sorted(net.items())), conflicts=sorted(conflicts),
                    duplicates=sorted(dups), forks=self.forks())

# ---------------- test harness ----------------
PEOPLE = ["asha", "bala", "chirag"]
DEV = {p: Device(p) for p in PEOPLE + ["mallory", "asha2", "bala2", "bala_ai"]}   # asha2/bala2: second devices
ACKS = []

def new_replica(): return Replica(DEV["asha"].pk, "asha")

def sync(a, b, rng, owner=None):
    batch = list(a.store.values()); rng.shuffle(batch)
    for e in batch: b.receive(e)
    if owner:
        ack = b.make_ack(DEV[owner]); ACKS.append(ack); a.receive_ack(ack); b.receive_ack(ack)

def group():
    reps = {p: new_replica() for p in PEOPLE}
    for p in PEOPLE[1:]:
        reps["asha"].receive(reps["asha"].make(DEV["asha"], "ADD_MEMBER", "m-" + p,
                                               {"member": p, "key": DEV[p].pk}))
    for p in PEOPLE[1:]:
        for e in list(reps["asha"].store.values()): reps[p].receive(e)
    return reps

def exp(total, payer="bala", debtor="asha"):
    return {"paid_by": [[payer, total]], "owed_by": [[debtor, total]]}
def pay(a, f="asha", t="bala"): return {"from": f, "to": t, "amount": a}
def do(r, name, *args):
    e = r.make(DEV[name], *args); return e, r.receive(e)
def resign(e, name):
    e["id"] = hid(e); e["sig"] = DEV[name].sign(e["id"]); return e

def scenarios():
    rng = random.Random(0); ok = []
    def check(name, cond):
        print(("PASS " if cond else "FAIL ") + name); ok.append(bool(cond))
    def merge(g):
        for _ in range(2):
            for a in g.values():
                for b in g.values(): sync(a, b, rng)
        s = [r.state() for r in g.values()]
        assert all(x == s[0] for x in s), s
        return s[0]
    def gossip_acks(g):
        for r in g.values():
            for a in ACKS: r.receive_ack(a)
        return merge(g)
    def base():
        ACKS.clear(); g = group(); do(g["bala"], "bala", "EXPENSE", "dinner", exp(1500)); merge(g); return g
    def backdate(g, old):
        e = g["asha"].make(DEV["asha"], "CORRECT", "dinner", exp(100))
        e["seen"] = old
        e["prev"] = sorted(g["asha"].heads({i for i in old if g["asha"].store[i]["obj"] == "dinner"}))
        return g["asha"].receive(resign(e, "asha"))

    g = base(); do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); do(g["asha"], "asha", "PAY", "p1", pay(1500))
    check("1 paid before seeing correction -> asha +300", merge(g)["net"]["asha"] == 300)
    g = base(); do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); do(g["asha"], "asha", "CORRECT", "dinner", exp(1400))
    s = merge(g); check("2 concurrent corrections -> conflict, expense left out", s["conflicts"] == ["dinner"] and s["net"]["asha"] == 0)
    do(g["bala"], "bala", "CORRECT", "dinner", exp(1100)); s = merge(g)
    check("3 resolution clears conflict", not s["conflicts"] and s["net"]["asha"] == -1100)
    g = base(); do(g["asha"], "asha", "PAY", "p1", pay(1500)); do(g["bala"], "bala", "PAY", "p2", pay(1500))
    s = merge(g); check("4 both record payment -> both count, flagged", s["net"]["asha"] == 1500 and len(s["duplicates"]) == 1)
    do(g["bala"], "bala", "VOID_PAY", "p2", {}); s = merge(g)
    check("5 void duplicate -> settled", s["net"]["asha"] == 0 and not s["duplicates"])
    g = base(); do(g["asha"], "asha", "PAY", "p1", pay(200)); do(g["asha"], "asha", "PAY", "p2", pay(300))
    check("6 two instalments add up", merge(g)["net"]["asha"] == -1000)

    g = base()
    _, out = do(g["chirag"], "chirag", "CORRECT", "dinner", exp(1)); check("7 uninvolved member cannot correct", out == "rejected")
    e = g["bala"].make(DEV["bala"], "CORRECT", "dinner", exp(900)); e["data"] = exp(1)
    check("8 tampered entry rejected (hash)", g["asha"].receive(e) == "rejected")
    e = g["bala"].make(DEV["bala"], "CORRECT", "dinner", exp(900)); e["sig"] = DEV["chirag"].sign(e["id"])
    check("8b signature by another key rejected (Ed25519)", g["asha"].receive(e) == "rejected")
    e = g["asha"].make(DEV["mallory"], "EXPENSE", "x", exp(5, "bala", "asha"))
    check("9 non-member key rejected", g["asha"].receive(e) == "rejected")
    e = g["bala"].make(DEV["bala"], "EXPENSE", "y", exp(5))
    e2 = {k: e[k] for k in reversed(list(e))}
    check("9b canonical CBOR: id independent of field order", hid(e2) == e["id"])
    e = g["bala"].make(DEV["bala"], "EXPENSE", "z", {"paid_by": [["bala", 5]], "owed_by": [["chirag", 2], ["asha", 3]]})
    check("9c non-canonical list order rejected", g["bala"].receive(resign(e, "bala")) == "rejected")
    e = g["asha"].make(DEV["asha"], "ADD_MEMBER", "m-dev", {"member": "dev", "key": DEV["mallory"].pk.upper()})
    check("9d hex must be lowercase (a key has exactly one spelling)", g["asha"].receive(e) == "rejected")

    g = base(); a = g["asha"].make(DEV["asha"], "PAY", "p1", pay(100)); b = g["asha"].make(DEV["asha"], "PAY", "p2", pay(100))
    g["bala"].receive(a); g["chirag"].receive(b); s = merge(g)
    check("10 same-key concurrent duplicate flagged (and key fork shown)", len(s["duplicates"]) == 1 and s["forks"] == ["asha"])
    g = base(); do(g["asha"], "asha", "PAY", "p1", pay(100)); do(g["asha"], "asha", "PAY", "p2", pay(100))
    s = merge(g); check("11 causal repeat payment not flagged", not s["duplicates"] and not s["forks"])

    g = base(); old = sorted(g["asha"].heads(g["asha"].store))
    do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng, owner="asha")
    out = backdate(g, old); s12 = gossip_acks(g)
    check("12 backdate after checkpoint: accepted, proof on all phones, balances same + zero-sum",
          out == "stored" and s12["forks"] == ["asha"] and s12["conflicts"] == ["dinner"] and sum(s12["net"].values()) == 0)

    g = base(); do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng, owner="asha")
    do(g["asha"], "asha", "CORRECT", "dinner", exp(1000)); s = gossip_acks(g)
    check("12b honest edit after checkpoint: no proof", not s["forks"] and not s["conflicts"])

    g = base(); old = sorted(g["asha"].heads(g["asha"].store))
    do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng)
    backdate(g, old); s13 = gossip_acks(g)
    g = base(); do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); do(g["asha"], "asha", "CORRECT", "dinner", exp(100))
    honest = gossip_acks(g)
    check("13 backdate without checkpoint == honest offline conflict (indistinguishable)",
          s13 == honest and not s13["forks"] and s13["conflicts"] == ["dinner"])

    def coverup(naive):
        g = base(); old = sorted(g["asha"].heads(g["asha"].store))
        do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng, owner="asha")
        ack1 = ACKS[-1]; backdate(g, old); ack2 = g["asha"].make_ack(DEV["asha"])
        c = new_replica()
        for e in list(g["asha"].store.values()): c.receive(e)
        c.receive_ack(ack2, naive=naive); c.receive_ack(ack1, naive=naive)
        return c.forks()
    check("14 naive pruning ERASES the proof (why the rule is needed)", not coverup(True))
    check("14 safe pruning keeps the proof", coverup(False) == ["asha"])

    g = base(); old = sorted(g["asha"].heads(g["asha"].store))
    do(g["asha"], "asha", "CORRECT", "dinner", exp(900))
    e = g["asha"].make(DEV["asha"], "CORRECT", "dinner", exp(800)); e["seen"] = old
    e["prev"] = sorted(g["asha"].heads({i for i in old if g["asha"].store[i]["obj"] == "dinner"}))
    g["chirag"].receive(resign(e, "asha")); s15 = merge(g)
    check("15 entry-vs-entry fork caught with no checkpoints",
          s15["forks"] == ["asha"] and s15["conflicts"] == ["dinner"] and sum(s15["net"].values()) == 0)

    # 16: checkpoint flood from one key is bounded and changes nothing
    g = base()
    for k in range(25): do(g["bala"], "bala", "EXPENSE", f"b{k}", exp(100, "bala", "asha"))
    for k in range(25): do(g["chirag"], "chirag", "EXPENSE", f"c{k}", exp(100, "chirag", "asha"))
    bl = [i for k in range(25) for i in g["bala"].objs[f"b{k}"]]
    cl = [i for k in range(25) for i in g["chirag"].objs[f"c{k}"]]
    clean = merge(g)
    flood = []
    for bi in bl:                                      # 625 checkpoints, most pairwise incomparable
        for ci in cl:
            a = dict(group=g["asha"].group, author=DEV["asha"].pk, heads=sorted([bi, ci]))
            a["id"] = ack_id(a); a["sig"] = DEV["asha"].sign(a["id"]); flood.append(a)
    frng = random.Random(16)
    for _ in range(5000):                              # checkpoints naming entries that do not exist
        a = dict(group=g["asha"].group, author=DEV["asha"].pk, heads=[f"{frng.getrandbits(256):064x}"])
        a["id"] = ack_id(a); a["sig"] = DEV["asha"].sign(a["id"]); flood.append(a)
    for _ in range(1000):                              # a key that is not a member
        a = dict(group=g["asha"].group, author=DEV["mallory"].pk, heads=sorted([bl[0]]))
        a["id"] = ack_id(a); a["sig"] = DEV["mallory"].sign(a["id"]); flood.append(a)
        bl = bl[1:] + bl[:1]
    honest_ack = g["bala"].make_ack(DEV["bala"]); flood.append(honest_ack)
    frng.shuffle(flood)
    r = new_replica()
    for e in g["bala"].store.values(): r.receive(e)
    outs = defaultdict(int)
    for a in flood: outs[r.receive_ack(a)] += 1
    s16 = r.state(); kept, pend, wit = r.ack_load(DEV["asha"].pk)
    check(f"16 flood of {len(flood)} checkpoints: asha key holds {kept} kept + {pend} pending + {wit} witness, "
          f"mallory 0, bala 1, balances unchanged, proof found",
          kept <= 1 and pend <= ACK_PENDING and wit <= 2 and s16["forks"] == ["asha"]
          and sum(r.ack_load(DEV["mallory"].pk)) == 0 and r.ack_load(DEV["bala"].pk)[0] == 1
          and s16["net"] == clean["net"] and sum(s16["net"].values()) == 0)
    print("    outcomes:", dict(sorted(outs.items())))

    # ---- v1.0: objection lock ----
    global LOCK
    def fake(g):
        ACKS.clear(); do(g["bala"], "bala", "EXPENSE", "fake", exp(1500)); merge(g)
        do(g["asha"], "asha", "VOID", "fake", {}); return merge(g)
    LOCK = False; g = group(); fake(g); _, out = do(g["bala"], "bala", "CORRECT", "fake", exp(1500))
    check("17a (v0.9 rules) edit war: payer overrides debtor's VOID", out == "stored" and merge(g)["net"]["asha"] == -1500)
    LOCK = True; g = group(); fake(g); _, out = do(g["bala"], "bala", "CORRECT", "fake", exp(1500))
    check("17b objection lock: re-charge after VOID rejected", out == "rejected" and merge(g)["net"]["asha"] == 0)
    g = group(); do(g["bala"], "bala", "EXPENSE", "fake", exp(1500)); merge(g)
    do(g["asha"], "asha", "VOID", "fake", {}); do(g["bala"], "bala", "CORRECT", "fake", exp(1700))   # concurrent
    s = merge(g); check("17c re-charge concurrent with VOID -> quarantined, asha not charged",
                        s["conflicts"] == ["fake"] and s["net"]["asha"] == 0)
    _, o1 = do(g["bala"], "bala", "CORRECT", "fake", exp(1500)); s1 = merge(g)
    _, o3 = do(g["asha"], "asha", "CORRECT", "fake", exp(900)); s2 = merge(g)
    g = group(); fake(g); _, o2 = do(g["bala"], "bala", "CORRECT", "fake", exp(1500, "bala", "chirag"))
    check("17d after the conflict bala cannot charge asha; asha can consent herself; bala can still re-assign to others",
          o1 == "rejected" and s1["net"]["asha"] == 0 and o3 == "stored" and s2["net"]["asha"] == -900
          and not s2["conflicts"] and o2 == "stored")

    # ---- v1.0: several devices per person ----
    def add_dev(g, owner, dev):
        e = g[owner].make(DEV[owner], "ADD_DEVICE", "d-" + dev, {"member": owner, "key": DEV[dev].pk})
        out = g[owner].receive(e); merge(g); return out
    def backdate_as(g, dev, old, data, obj="dinner"):
        r = g["asha"]; e = r.make(DEV[dev], "CORRECT", obj, data); e["seen"] = old
        hist = set(old).union(*(r.anc[i] for i in old))
        e["prev"] = sorted(r.heads({i for i in hist if r.store[i]["obj"] == obj}))
        return r.receive(resign(e, dev)), e
    g = base(); add_dev(g, "asha", "asha2")
    e = g["bala"].make(DEV["bala"], "ADD_DEVICE", "d-x", {"member": "asha", "key": DEV["mallory"].pk})
    bad = g["bala"].receive(e)
    do(g["asha"], "asha", "CORRECT", "dinner", exp(900)); do(g["chirag"], "asha2", "CORRECT", "dinner", exp(800))
    s = merge(g); check("18 two honest devices of asha edit offline -> conflict, NO fork proof; others cannot add asha's devices",
                        bad == "rejected" and s["conflicts"] == ["dinner"] and not s["forks"])

    g = base(); add_dev(g, "asha", "asha2"); old = sorted(g["asha"].heads(g["asha"].store))
    do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng, owner="asha")
    out, _ = backdate_as(g, "asha2", old, exp(100)); s = gossip_acks(g)
    check("19a LIMIT: backdate through a device added BEFORE the checkpoint -> no proof (= honest 2nd device)",
          out == "stored" and not s["forks"] and s["conflicts"] == ["dinner"])
    g = base(); old = sorted(g["asha"].heads(g["asha"].store))
    do(g["bala"], "bala", "CORRECT", "dinner", exp(1200)); sync(g["bala"], g["asha"], rng, owner="asha")
    add_dev(g, "asha", "asha2"); out1, _ = backdate_as(g, "asha2", old, exp(100))
    r = g["asha"]; d = r.make(DEV["asha"], "ADD_DEVICE", "d-asha3", {"member": "asha", "key": DEV["mallory"].pk})
    d["seen"] = old; r.receive(resign(d, "asha"))                      # backdated device registration
    out2, _ = backdate_as(g, "mallory", sorted(set(old) | {d["id"]}), exp(100)); s = gossip_acks(g)
    check("19b device added AFTER the checkpoint inherits its history: backdate rejected; "
          "backdating the registration itself -> fork proof on asha",
          out1 == "rejected" and out2 == "stored" and s["forks"] == ["asha"])

    def fork_vs_two_devices(second):
        g = base(); add_dev(g, "asha", "asha2"); old = sorted(g["asha"].heads(g["asha"].store))
        do(g["asha"], "asha", "PAY", "p1", pay(700)); do(g["asha"], "asha", "CORRECT", "dinner", exp(900))
        _, c = backdate_as(g, second, old, exp(800))          # branch 2 is a chain: CORRECT, then PAY on top
        e = g["asha"].make(DEV[second], "PAY", "p2", pay(700)); e["seen"] = [c["id"]]; g["asha"].receive(resign(e, second))
        return merge(g)
    a, b = fork_vs_two_devices("asha"), fork_vs_two_devices("asha2")
    strip = lambda s: {k: v for k, v in s.items() if k != "forks"}
    check("20 equivocation by one key == same entries from an honest 2nd device (balances, conflicts, duplicates)",
          a["forks"] == ["asha"] and not b["forks"] and strip(a) == strip(b) and a["conflicts"] and a["duplicates"])

    g = base(); ck = g["bala"].make_ack(DEV["bala"]); r = new_replica()
    first = r.receive_ack(ck)                         # bala's membership entry not here yet
    for e in g["bala"].store.values(): r.receive(e)
    again = r.receive_ack(ck)                         # next sync session re-sends kept checkpoints
    check("21 checkpoint from a key not yet known is refused; the re-send in the next session is kept",
          first == "rejected" and again == "stored")

    # ---- v1.1: AI agent as a scoped key. Assume the model is fully fooled (prompt injection). ----
    g = group(); ACKS.clear()
    reg = g["bala"].make(DEV["bala"], "ADD_AGENT", "a-bala", {"member": "bala", "key": DEV["bala_ai"].pk, "cap": 5000})
    g["bala"].receive(reg); merge(g)
    do(g["asha"], "asha", "EXPENSE", "rent", exp(9000, "asha", "bala")); merge(g)
    out = {}
    out["over_cap"]  = do(g["bala"], "bala_ai", "EXPENSE", "x1", exp(9000))[1]
    out["not_owner"] = do(g["bala"], "bala_ai", "EXPENSE", "x2", exp(100, "chirag", "asha"))[1]
    out["correct"]   = do(g["bala"], "bala_ai", "CORRECT", "rent", exp(1, "asha", "bala"))[1]
    out["void"]      = do(g["bala"], "bala_ai", "VOID", "rent", {})[1]
    e = g["bala"].make(DEV["bala_ai"], "ADD_DEVICE", "d-x", {"member": "bala", "key": DEV["mallory"].pk})
    out["add_key"]   = g["bala"].receive(e)
    out["in_scope"]  = do(g["bala"], "bala_ai", "EXPENSE", "x3", exp(4000))[1]          # injected but within scope
    s1 = merge(g); do(g["asha"], "asha", "VOID", "x3", {}); s2 = merge(g)
    check("22 fooled AI agent: over cap, not-owner-paid, correct, void, add key all rejected; "
          "in-scope fake charge counts, is attributed, and asha's VOID removes it",
          all(out[k] == "rejected" for k in ("over_cap", "not_owner", "correct", "void", "add_key"))
          and out["in_scope"] == "stored" and s1["net"]["asha"] == 9000 - 4000 and s2["net"]["asha"] == 9000
          and g["asha"].store[g["asha"].heads(g["asha"].objs["x3"]).pop()]["type"] == "VOID")

    # ---- v1.2: optional note ----
    g = group(); ACKS.clear()
    _, o1 = do(g["bala"], "bala", "EXPENSE", "n1", dict(exp(500), note="Dinner at Toit"))
    _, o2 = do(g["bala"], "bala", "EXPENSE", "n2", dict(exp(500), note=""))
    _, o3 = do(g["bala"], "bala", "EXPENSE", "n3", dict(exp(500), note="x" * (NOTE_MAX + 1)))
    _, o4 = do(g["bala"], "bala", "EXPENSE", "n4", dict(exp(500), note=7))
    _, o5 = do(g["bala"], "bala", "EXPENSE", "n5", dict(exp(500), memo="x"))
    _, o6 = do(g["asha"], "asha", "PAY", "n6", dict(pay(500), note="UPI"))
    check("23a note: optional, 1..NOTE_MAX chars, str only; no other extra keys",
          (o1, o2, o3, o4, o5, o6) == ("stored", "rejected", "rejected", "rejected", "rejected", "stored")
          and merge(g)["net"]["asha"] == -500 + 500)
    g = base()
    do(g["bala"], "bala", "CORRECT", "dinner", dict(exp(1500), note="a")); do(g["asha"], "asha", "CORRECT", "dinner", dict(exp(1500), note="b"))
    s = merge(g); check("23b concurrent note-only edits -> conflict (note is signed data)", s["conflicts"] == ["dinner"])
    g = base(); do(g["asha"], "asha", "PAY", "p1", dict(pay(1500), note="cash")); do(g["bala"], "bala", "PAY", "p2", pay(1500))
    s = merge(g); check("23c duplicate flag ignores the note", len(s["duplicates"]) == 1 and s["net"]["asha"] == 1500)

    # ---- v1.5: itemised expenses ----
    g = group(); ACKS.clear()
    two = {"paid_by": [["bala", 900]], "owed_by": [["asha", 500], ["bala", 400]]}
    ok_items = [["Paneer", [["asha", 300], ["bala", 300]]], ["Lassi", [["asha", 200]]], ["Tip", [["bala", 100]]]]
    _, i1 = do(g["bala"], "bala", "EXPENSE", "i1", dict(two, items=ok_items))
    _, i2 = do(g["bala"], "bala", "EXPENSE", "i2", dict(two, items=[["Paneer", [["asha", 500], ["bala", 300]]]]))  # sums differ
    _, i3 = do(g["bala"], "bala", "EXPENSE", "i3", dict(two, items=[]))                                             # empty list
    _, i4 = do(g["bala"], "bala", "EXPENSE", "i4", dict(two, items=[["", [["asha", 500], ["bala", 400]]]]))         # empty label
    _, i5 = do(g["bala"], "bala", "EXPENSE", "i5", dict(two, items=[["x" * (ITEM_LABEL_MAX + 1), [["asha", 500], ["bala", 400]]]]))
    _, i6 = do(g["bala"], "bala", "EXPENSE", "i6", dict(two, items=[["A", [["bala", 400], ["asha", 500]]]]))       # unsorted side
    _, i7 = do(g["bala"], "bala", "EXPENSE", "i7", dict(two, items=[["A", [["asha", 500]]], ["B", [["bala", 400], ["chirag", 0]]]]))
    _, i8 = do(g["bala"], "bala", "EXPENSE", "i8", dict(two, items=[["A", [["asha", 500], ["bala", 400]]]] * (ITEMS_MAX + 1)))
    _, i9 = do(g["asha"], "asha", "PAY", "i9", dict(pay(500), items=ok_items))                                       # PAY never itemised
    s = merge(g)
    check("27a items: optional, 1..ITEMS_MAX, labelled, each side well formed, adding up to owed_by exactly",
          (i1, i2, i3, i4, i5, i6, i7, i8, i9) == ("stored",) + ("rejected",) * 8 and s["net"]["asha"] == -500)
    g = base()
    do(g["bala"], "bala", "CORRECT", "dinner", dict(exp(1500), items=[["Thali", [["asha", 1500]]]]))
    do(g["asha"], "asha", "CORRECT", "dinner", dict(exp(1500), items=[["Biryani", [["asha", 1500]]]]))
    s = merge(g); check("27b concurrent edits that differ only in items -> conflict (items are signed data)", s["conflicts"] == ["dinner"])

    # ---- v1.5: dated expenses ----
    g = group(); ACKS.clear()
    T = 1764912000000                             # 2025-12-05 05:20 UTC; its UTC day is 2025-12-05
    dated = lambda obj, date, t=T, kind="EXPENSE", data=None: do(g["bala"], "bala", kind, obj, dict(data or exp(100), date=date), t)[1]
    got = [dated("d1", "2025-12-05"), dated("d2", "2025-12-01"), dated("d3", "2025-12-06"), dated("d4", "2024-12-04"),
           dated("d5", "2025-12-07"), dated("d6", "1999-12-31"), dated("d7", "2025-02-29"), dated("d8", "2025-2-03"),
           dated("d9", "05-12-2025"), dated("d10", 20427), dated("d11", "2025-12-05T00:00"), dated("d12", "２０２５-12-05"),
           dated("d13", "2024-02-29", T - 600 * DAY_MS), dated("d14", "2025-12-01", kind="PAY", data=pay(100)),
           dated("d15", ""), dated("d16", "2000-01-01"), dated("d1", "2025-12-01", kind="CORRECT"),
           dated("d18", "2000-01-01", 0)]
    check("27c date: optional real YYYY-MM-DD day, from DATE_FLOOR to one day after the entry's own day",
          got == ["stored"] * 4 + ["rejected"] * 8 + ["stored"] + ["rejected"] * 2 + ["stored"] * 2 + ["rejected"])
    s = merge(g); check("27d a date never changes balances", s["net"]["asha"] == -600 and s["net"]["bala"] == 600)
    g = base()
    do(g["bala"], "bala", "CORRECT", "dinner", dict(exp(1500), date="2025-12-01"), T)
    do(g["asha"], "asha", "CORRECT", "dinner", dict(exp(1500), date="2025-12-02"), T)
    s = merge(g); check("27e concurrent edits that differ only in date -> conflict (the date is signed data)", s["conflicts"] == ["dinner"])

    # ---- v1.3: member removal ----
    g = group(); ACKS.clear()
    do(g["chirag"], "chirag", "EXPENSE", "lunch", exp(900, "chirag", "asha")); merge(g)
    _, by_bala = do(g["bala"], "bala", "REMOVE_MEMBER", "r-chirag", {"member": "chirag"})
    _, self_rm = do(g["asha"], "asha", "REMOVE_MEMBER", "r-asha", {"member": "asha"})
    _, ghost = do(g["asha"], "asha", "REMOVE_MEMBER", "r-zed", {"member": "zed"})
    _, rm = do(g["asha"], "asha", "REMOVE_MEMBER", "r-chirag", {"member": "chirag"}); merge(g)
    _, twice = do(g["asha"], "asha", "REMOVE_MEMBER", "r-chirag2", {"member": "chirag"})
    check("24a only the creator removes, never themself, only a member, only once",
          (by_bala, self_rm, ghost, rm, twice) == ("rejected", "rejected", "rejected", "stored", "rejected"))
    _, w = do(g["chirag"], "chirag", "EXPENSE", "x", exp(100, "chirag", "bala"))
    _, n = do(g["chirag"], "chirag", "NOTE", "n-x", {"text": "hi"})
    _, c = do(g["bala"], "bala", "EXPENSE", "y", exp(300, "bala", "chirag"))
    check("24b after seeing the removal: they write nothing, and can't be charged anew",
          (w, n, c) == ("rejected", "rejected", "rejected"))
    _, p = do(g["asha"], "asha", "PAY", "p-chirag", pay(900, "asha", "chirag")); s = merge(g)
    check("24c their debts stay and can still be settled", p == "stored" and s["net"]["chirag"] == 0 and sum(s["net"].values()) == 0)
    _, keep = do(g["asha"], "asha", "CORRECT", "lunch", exp(600, "chirag", "asha"))
    _, add = do(g["bala"], "bala", "EXPENSE", "z", exp(200, "bala", "asha")); merge(g)
    _, add2 = do(g["bala"], "bala", "CORRECT", "z", {"paid_by": [["bala", 200]], "owed_by": [["asha", 100], ["chirag", 100]]})
    check("24d a CORRECT may keep a removed person already involved, not add one",
          (keep, add, add2) == ("stored", "stored", "rejected"))
    g = group(); ACKS.clear()
    do(g["asha"], "asha", "REMOVE_MEMBER", "r-chirag", {"member": "chirag"})
    _, before = do(g["chirag"], "chirag", "EXPENSE", "e", exp(500, "chirag", "bala"))   # hasn't seen it yet
    s = merge(g)
    check("24e LIMIT: an entry made before seeing the removal stands, identically everywhere",
          before == "stored" and s["net"]["chirag"] == 500 and sum(s["net"].values()) == 0)
    _, readd = do(g["asha"], "asha", "ADD_MEMBER", "m-chirag2", {"member": "chirag", "key": DEV["mallory"].pk})
    check("24f a removed name stays reserved", readd == "rejected")

    # ---- v1.3: notes board ----
    g = group(); ACKS.clear(); before = merge(g)
    _, n1 = do(g["bala"], "bala", "NOTE", "n-1", {"text": "Rent due on the 5th"})
    _, long = do(g["bala"], "bala", "NOTE", "n-2", {"text": "x" * (NOTE_TEXT_MAX + 1)})
    _, empty = do(g["bala"], "bala", "NOTE", "n-3", {"text": ""}); merge(g)
    _, other = do(g["asha"], "asha", "VOID_NOTE", "n-1", {})
    _, mine = do(g["bala"], "bala", "VOID_NOTE", "n-1", {})
    _, cross = do(g["bala"], "bala", "VOID", "dinner-x", {})
    s = merge(g)
    check("25a notes: any member posts, only the author removes, balances untouched",
          (n1, long, empty, other, mine, cross) == ("stored", "rejected", "rejected", "rejected", "stored", "rejected")
          and s["net"] == before["net"])
    g = group(); ACKS.clear()
    do(g["bala"], "bala", "NOTE", "n-1", {"text": "a"}); merge(g)
    do(g["bala"], "bala", "VOID_NOTE", "n-1", {}); do(g["chirag"], "chirag", "EXPENSE", "e", exp(10, "chirag", "bala"))
    _, x = do(g["asha"], "asha", "EXPENSE", "n-1", exp(10))
    s = merge(g)
    check("25b note objects never count or conflict, and can't be reused for money",
          not s["conflicts"] and x == "rejected")

    # ---- v1.4: ghosts ----
    def ghost(r, name, obj=None): return do(r, "asha", "ADD_GHOST", obj or "g-" + name, {"member": name})[1]
    g = group(); ACKS.clear()
    _, by_bala = do(g["bala"], "bala", "ADD_GHOST", "g-x", {"member": "x"})
    taken, raj, again = ghost(g["asha"], "bala"), ghost(g["asha"], "raj"), ghost(g["asha"], "raj", "g-raj2")
    merge(g)
    check("26a only the creator adds ghosts, under a fresh name that then stays reserved",
          (by_bala, taken, raj, again) == ("rejected", "rejected", "stored", "rejected"))
    _, cab = do(g["bala"], "bala", "EXPENSE", "cab", exp(600, "raj", "bala"))
    _, tea = do(g["chirag"], "chirag", "EXPENSE", "tea", exp(300, "raj", "bala"))
    _, solo = do(g["asha"], "asha", "EXPENSE", "solo", exp(100, "raj", "raj")); merge(g)
    _, c_ed = do(g["chirag"], "chirag", "CORRECT", "tea", exp(200, "raj", "bala"))
    _, a_ed = do(g["asha"], "asha", "CORRECT", "tea", exp(250, "raj", "bala"))
    _, a_pay = do(g["asha"], "asha", "PAY", "p-raj", pay(250, "bala", "raj"))
    _, c_pay = do(g["chirag"], "chirag", "PAY", "p-raj2", pay(100, "bala", "raj")); s = merge(g)
    check("26b anyone charges a ghost; the creator speaks for it (edits, records its payments)",
          (cab, tea, solo, c_ed, a_ed, a_pay, c_pay) == ("stored",) * 3 + ("rejected", "stored", "stored", "rejected")
          and s["net"]["raj"] == 600 + 250 - 250 and sum(s["net"].values()) == 0)
    before = s["net"]
    _, a1 = do(g["bala"], "bala", "ASSIGN_GHOST", "a-raj", {"member": "raj", "to": "bala"})
    _, a2 = do(g["asha"], "asha", "ASSIGN_GHOST", "a-raj", {"member": "raj", "to": "zed"})
    _, a3 = do(g["asha"], "asha", "ASSIGN_GHOST", "a-sam", {"member": "sam", "to": "bala"})
    _, a4 = do(g["asha"], "asha", "ASSIGN_GHOST", "a-raj", {"member": "raj", "to": "chirag"}); s = merge(g)
    _, a5 = do(g["asha"], "asha", "ASSIGN_GHOST", "a-raj2", {"member": "raj", "to": "bala"})
    _, readd = do(g["asha"], "asha", "ADD_MEMBER", "m-raj", {"member": "raj", "key": DEV["mallory"].pk})
    check("26c the creator assigns a ghost once, to a real member; its money folds into theirs; the name stays reserved",
          (a1, a2, a3, a4, a5, readd) == ("rejected",) * 3 + ("stored", "rejected", "rejected")
          and "raj" not in s["net"] and s["net"]["chirag"] == before["chirag"] + before["raj"] and sum(s["net"].values()) == 0)
    _, new = do(g["bala"], "bala", "EXPENSE", "new", exp(100, "raj", "bala"))
    _, newp = do(g["bala"], "bala", "PAY", "p-new", pay(100, "bala", "raj"))
    _, a_void = do(g["asha"], "asha", "VOID", "solo", {})
    _, c_void = do(g["chirag"], "chirag", "VOID", "solo", {})
    _, keep = do(g["bala"], "bala", "CORRECT", "cab", exp(700, "raj", "bala"))
    check("26d after assigning: no new entries name the ghost; the member, not the creator, speaks for it",
          (new, newp, a_void, c_void, keep) == ("rejected", "rejected", "rejected", "stored", "stored"))
    g = group(); ACKS.clear(); ghost(g["asha"], "raj"); merge(g)
    do(g["asha"], "asha", "ASSIGN_GHOST", "a-raj", {"member": "raj", "to": "chirag"})
    _, late = do(g["bala"], "bala", "EXPENSE", "late", exp(400, "raj", "bala"))   # hasn't seen it
    s = merge(g)
    check("26e an entry made before seeing the assignment stands, and folds into the member everywhere",
          late == "stored" and s["net"]["chirag"] == 400 and "raj" not in s["net"])
    r = new_replica(); asha = "asha"
    for n in ("raj", "sam"): ghost(r, n)
    _, e1 = do(r, asha, "EXPENSE", "trip", {"paid_by": [["raj", 900]], "owed_by": [["asha", 300], ["raj", 300], ["sam", 300]]})
    _, e2 = do(r, asha, "CORRECT", "trip", {"paid_by": [["sam", 900]], "owed_by": [["asha", 300], ["raj", 300], ["sam", 300]]})
    _, e3 = do(r, asha, "PAY", "p", pay(300, "raj", "sam")); s = r.state()
    check("26f solo group: the creator alone runs everything through ghosts",
          (e1, e2, e3) == ("stored",) * 3 and s["net"] == {"asha": -300, "raj": 0, "sam": 300})
    g = group(); ACKS.clear(); ghost(g["asha"], "raj"); merge(g)
    do(g["bala"], "bala", "EXPENSE", "cab", exp(600, "raj", "bala"))
    do(g["asha"], "asha", "EXPENSE", "solo", exp(100, "raj", "raj")); before = merge(g)
    _, claim = do(g["asha"], "asha", "ADD_MEMBER", "m-raj", {"member": "raj", "key": DEV["mallory"].pk})
    _, again = do(g["asha"], "asha", "ADD_MEMBER", "m-raj2", {"member": "raj", "key": DEV["bala2"].pk})
    _, assign = do(g["asha"], "asha", "ASSIGN_GHOST", "a-raj", {"member": "raj", "to": "bala"}); s = merge(g)
    r = g["asha"]
    _, a_void = do(r, "asha", "VOID", "solo", {})
    _, own = do(r, "mallory", "VOID", "solo", {})
    _, new = do(r, "bala", "EXPENSE", "new", exp(50, "raj", "bala"))
    check("26g joining under a ghost's name claims it: same balances, they speak for it, the name stays in use",
          (claim, again, assign, a_void, own, new) == ("stored", "rejected", "rejected", "rejected", "stored", "stored")
          and s["net"] == before["net"])
    return all(ok)

DEVICES = PEOPLE + ["asha2"]                          # asha has a phone and a laptop
def person(d): return "asha" if d == "asha2" else d

def random_run(seed, steps=60):
    rng = random.Random(seed); g = group(); ACKS.clear()
    d = g["asha"].make(DEV["asha"], "ADD_DEVICE", "d-asha2", {"member": "asha", "key": DEV["asha2"].pk})
    g["asha"].receive(d); g["asha2"] = new_replica()
    g["asha"].receive(g["asha"].make(DEV["asha"], "ADD_GHOST", "g-gus", {"member": "gus"}))   # v1.4
    for r in g.values():
        for e in list(g["asha"].store.values()): r.receive(e)
    for n in range(steps):
        dev = rng.choice(DEVICES); who = person(dev); r = g[dev]
        if rng.random() < 0.3:
            to = rng.choice(DEVICES); sync(r, g[to], rng, owner=to); continue
        other = rng.choice([p for p in PEOPLE + ["gus"] if p != who]); a = rng.choice([100, 200, 500])
        exps = [o for o in r.objs if o.startswith("e")]; ps = [o for o in r.objs if o.startswith("p")]
        k = rng.choice(["EXPENSE", "CORRECT", "VOID", "PAY", "CORRECT_PAY", "VOID_PAY", "NOTE", "VOID_NOTE", "ASSIGN_GHOST"])
        notes = [o for o in r.objs if o.startswith("n")]
        if k == "ASSIGN_GHOST": args = (k, f"a{n}", {"member": "gus", "to": rng.choice(PEOPLE)})
        elif k == "NOTE": args = (k, f"n{n}", {"text": f"note {n}"})
        elif k == "VOID_NOTE" and notes: args = (k, rng.choice(notes), {})
        elif k == "EXPENSE":
            d = dict(exp(a, who, other), **({"note": f"n{n}"} if n % 3 else {}))
            if n % 4 == 0: d["items"] = [["Main", [[other, a - 50]]], ["Side", [[other, 50]]]]   # v1.5
            args = (k, f"e{n}", d)
            if n % 5 == 0: d["date"] = "2025-12-01"; args += (1764912000000,)                    # v1.5
        elif k == "PAY": args = (k, f"p{n}", pay(a, *rng.sample([who, other], 2)))
        elif k in ("CORRECT", "VOID") and exps:
            args = (k, rng.choice(exps), exp(a, who, other) if k == "CORRECT" else {})
        elif k in ("CORRECT_PAY", "VOID_PAY") and ps:
            o = rng.choice(ps)
            first = next(r.store[i]["data"] for i in r.objs[o] if r.store[i]["type"] == "PAY")
            args = (k, o, dict(first, amount=a) if k == "CORRECT_PAY" else {})
        else: continue
        do(r, dev, *args)
    everything = {}
    for r in g.values(): everything.update(r.store)
    states, kept = [], 0
    for _ in range(4):
        batch = list(everything.values()); rng.shuffle(batch); batch += rng.sample(batch, 5)
        acks = ACKS[:]; rng.shuffle(acks)
        r = new_replica()
        part = acks[: len(acks) // 2] if rng.random() < 0.5 else acks
        # each replica gets a different subset of checkpoints, mixed in with the entries,
        # so many arrive before their heads; states must still be identical
        mixed = [("e", x) for x in batch] + [("a", a) for a in part]; rng.shuffle(mixed)
        for kind, x in mixed:
            r.receive(x) if kind == "e" else r.receive_ack(x)
        assert len(r.store) == len(everything) and not r.waiting, f"seed {seed}: entries lost"
        assert not r.proofs, f"seed {seed}: false fork proof among honest devices"
        for p in DEVICES:
            k_, pend, _ = r.ack_load(DEV[p].pk)
            assert k_ <= 1 and pend <= ACK_PENDING, f"seed {seed}: checkpoint bound broken"
        kept += len(r.acks); states.append(r.state())
    assert all(s == states[0] for s in states), f"seed {seed}: replicas differ"
    assert sum(states[0]["net"].values()) == 0, f"seed {seed}: nonzero sum"
    return len(everything), len(states[0]["conflicts"]), len(states[0]["duplicates"]), len(ACKS), kept // 4

def vectors(path="vectors.json"):
    """Deterministic vectors for the Rust port: same input must give the same bytes, id and signature."""
    r = new_replica(); out = []
    e = r.make(DEV["asha"], "ADD_MEMBER", "m-bala", {"member": "bala", "key": DEV["bala"].pk}); r.receive(e)
    e2 = r.make(DEV["asha"], "EXPENSE", "dinner", {"paid_by": [["asha", 150000]], "owed_by": [["asha", 75000], ["bala", 75000]]}); r.receive(e2)
    e3 = r.make(DEV["bala"], "EXPENSE", "chai", {"paid_by": [["bala", 4000]], "owed_by": [["asha", 2000], ["bala", 2000]],
                                               "note": "₹ Chai ☕ at Tápri"}, time=1764912000000); r.receive(e3)
    e4 = r.make(DEV["asha"], "EXPENSE", "thali", {"paid_by": [["asha", 90000]], "owed_by": [["asha", 50000], ["bala", 40000]],
                                                "items": [["Paneer tikka", [["asha", 30000], ["bala", 30000]]], ["Lassi", [["asha", 20000]]],
                                                          ["Tip", [["bala", 10000]]]], "note": "Lunch", "date": "2025-12-03"}, time=1764913000000); r.receive(e4)
    for x in (e, e2, e3, e4):
        body = {k: x[k] for k in FIELDS}
        out.append(dict(kind="entry", fields=body, cbor_hex=canon(body).hex(), id=x["id"], sig=x["sig"]))
    a = r.make_ack(DEV["bala"]); body = {k: a[k] for k in ACK_FIELDS}
    out.append(dict(kind="checkpoint", fields=body, cbor_hex=canon(body).hex(), id=a["id"], sig=a["sig"]))
    keys = {p: DEV[p].pk for p in ("asha", "bala")}
    json.dump(dict(note="Ed25519 seeds are sha256('seed-'+name); ids are sha256 of canonical CBOR",
                   public_keys=keys, group=r.group, vectors=out), open(path, "w"), indent=2)
    print("wrote", path)

if __name__ == "__main__":
    if "--vectors" in sys.argv: vectors(); sys.exit(0)
    good = scenarios()
    N = int(sys.argv[1]) if len(sys.argv) > 1 else 2000
    res = [random_run(s) for s in range(N)]
    print(f"{N} random runs OK; entries={sum(r[0] for r in res)}, checkpoints signed={sum(r[3] for r in res)}, "
          f"kept per replica={sum(r[4] for r in res)} (max 1 per key), runs with conflicts={sum(r[1]>0 for r in res)}, "
          f"with duplicate flags={sum(r[2]>0 for r in res)}, false fork proofs=0")
    sys.exit(0 if good else 1)
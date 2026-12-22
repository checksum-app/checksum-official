//! Replica: validation, causal storage and balances.
//! Ports Replica/allowed()/_one()/receive()/state() from ledger_sim.py (v1.3),
//! minus checkpoints/fork proofs (deferred — see sim/ledger_sim.py).
//! Scope: membership (ADD_MEMBER, ADD_DEVICE), scoped AI agent keys (ADD_AGENT),
//! expenses/payments with correct/void, the objection lock, balances, conflict
//! quarantine, duplicate-payment flagging.

use crate::{entry_id, verify, Entry};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

pub const MAX_AMOUNT: i64 = 1_000_000_000_000; // 10^12 paise, matches MAX in ledger_sim.py
pub const NOTE_MAX: usize = 200; // v1.2: max chars (code points) in an optional note, matches NOTE_MAX
pub const NOTE_TEXT_MAX: usize = 1000; // v1.3: max chars in a NOTE (notes board), matches NOTE_TEXT_MAX
pub const ITEMS_MAX: usize = 100; // v1.5: max sub-items in one expense, matches ITEMS_MAX
pub const ITEM_LABEL_MAX: usize = 80; // v1.5: max chars in a sub-item's label, matches ITEM_LABEL_MAX
pub const DATE_FLOOR: &str = "2000-01-01"; // v1.5: earliest day an expense may be dated, matches DATE_FLOOR
pub const DAY_MS: i64 = 86_400_000;
const PER_AUTHOR_CAP: usize = 10_000;
const GLOBAL_CAP: usize = 50_000;

const MEMBERSHIP: [&str; 3] = ["ADD_MEMBER", "ADD_DEVICE", "ADD_AGENT"];
const EXP: [&str; 3] = ["EXPENSE", "CORRECT", "VOID"];
const PAYK: [&str; 3] = ["PAY", "CORRECT_PAY", "VOID_PAY"];
const NOTES: [&str; 2] = ["NOTE", "VOID_NOTE"];
const GHOSTS: [&str; 2] = ["ADD_GHOST", "ASSIGN_GHOST"]; // v1.4

/// An entry plus its id and signature — what actually gets stored or sent
/// over the wire. (Entry itself holds only the 8 signed fields.)
#[derive(Debug, Clone)]
pub struct Envelope {
    pub entry: Entry,
    pub id: String,
    pub sig: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReceiveResult {
    Stored,
    Known,
    Rejected,
    Waiting,
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct State {
    pub net: BTreeMap<String, i64>,
    pub conflicts: Vec<String>,
    pub duplicates: Vec<[String; 2]>,
}

/// A set of entries by index: one bit each, so the ancestors of every entry in a group of
/// thousands still fit in a few megabytes (as sets of ids they took hundreds).
#[derive(Debug, Clone, Default)]
struct Bits(Vec<u64>);

impl Bits {
    fn has(&self, i: u32) -> bool {
        self.0.get(i as usize / 64).is_some_and(|w| w >> (i % 64) & 1 == 1)
    }
    fn add(&mut self, i: u32) {
        let w = i as usize / 64;
        if self.0.len() <= w {
            self.0.resize(w + 1, 0);
        }
        self.0[w] |= 1 << (i % 64);
    }
    fn join(&mut self, o: &Bits) {
        if self.0.len() < o.0.len() {
            self.0.resize(o.0.len(), 0);
        }
        self.0.iter_mut().zip(&o.0).for_each(|(a, b)| *a |= b);
    }
    fn count(&self) -> u32 {
        self.0.iter().map(|w| w.count_ones()).sum()
    }
}

/// The part of this history that somebody else's phone is known to hold: see [`Replica::held`].
#[derive(Debug, Clone, Default)]
pub struct Held(Bits);

/// Which part of the history to read: an entry's ancestors, or (None) all of it.
type Seen<'a> = Option<&'a Bits>;

pub struct Replica {
    group: String,
    creator_pk: String,
    creator_name: String,
    /// Every stored entry, in the order it was stored (so parents before children). An
    /// entry's place here is its index, which is what everything below refers to.
    log: Vec<Envelope>,
    index: HashMap<String, u32>,
    /// Each entry's ancestors, and how many there are.
    anc: Vec<Bits>,
    depth: Vec<u32>,
    /// Entries nothing stored has seen yet: the heads of the whole store.
    tips: BTreeSet<String>,
    objs: HashMap<String, Vec<u32>>,
    /// The entries that say who is in the group (MEMBERSHIP, REMOVE_MEMBER, GHOSTS), by id.
    /// There are few of them, so "who was a member, as this entry saw it" doesn't have to
    /// read the whole history.
    people: BTreeMap<String, u32>,
    waiting: HashMap<String, Envelope>,
    /// Missing entry -> the waiting entries to try again once it arrives.
    wanted: HashMap<String, Vec<String>>,
    /// Ids stored since the last take_fresh(), in the order they were stored (so
    /// parents always come before children) — including entries released from the
    /// waiting queue. Lets a caller persist exactly what was accepted.
    fresh: Vec<String>,
    /// Members whose phones sent entries this version can't read: a kind it doesn't know, or
    /// a field it doesn't know. Those are rejected (their meaning is unknown, so they can't be
    /// applied safely), and everything that author writes after them waits on them, so without
    /// this a phone on an older version would just stop receiving that person's changes,
    /// silently. The app shows "update to keep syncing" instead. Not persisted: a later sync
    /// finds them again.
    newer: BTreeSet<String>,
}

/// Every data key each kind of entry may carry in this version. An entry of a kind not here,
/// or with a key its kind doesn't list, was written by a newer version of the app.
fn known_keys(kind: &str) -> Option<&'static [&'static str]> {
    Some(match kind {
        "ADD_AGENT" => &["member", "key", "cap"],
        "ADD_MEMBER" | "ADD_DEVICE" => &["member", "key"],
        "VOID" | "VOID_PAY" | "VOID_NOTE" => &[],
        "REMOVE_MEMBER" | "ADD_GHOST" => &["member"],
        "ASSIGN_GHOST" => &["member", "to"],
        "NOTE" => &["text"],
        "EXPENSE" | "CORRECT" => &["paid_by", "owed_by", "note", "items", "date"],
        "PAY" | "CORRECT_PAY" => &["from", "to", "amount", "note"],
        _ => return None,
    })
}

/// Whether `e` (already found badly shaped for this version) looks written by a newer one.
pub fn from_newer_version(e: &Entry) -> bool {
    match known_keys(&e.kind) {
        None => true,
        Some(keys) => e.data.keys().any(|k| !keys.contains(&k.as_str())),
    }
}

/// Lowercase only, like the simulator's hex64: a key or id has exactly one spelling.
fn is_hex64(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

/// v1.2 note_ok: absent, or a string of 1..=NOTE_MAX chars.
fn note_ok(d: &BTreeMap<String, Value>) -> bool {
    match d.get("note") {
        None => true,
        Some(v) => v.as_str().is_some_and(|n| (1..=NOTE_MAX).contains(&n.chars().count())),
    }
}

/// The data keys besides an optional note, which must be exactly `keys`.
fn keys_are(d: &BTreeMap<String, Value>, keys: &[&str]) -> bool {
    keys_are_with(d, keys, &["note"])
}

/// The data keys besides the `optional` ones present, which must be exactly `keys`.
fn keys_are_with(d: &BTreeMap<String, Value>, keys: &[&str], optional: &[&str]) -> bool {
    let extra = optional.iter().filter(|k| d.contains_key(**k)).count();
    d.len() == keys.len() + extra && keys.iter().all(|k| d.contains_key(*k))
}

/// v1.5 items_ok: absent, or 1..=ITEMS_MAX `[label, side]` sub-items (label 1..=ITEM_LABEL_MAX
/// chars, side shaped like owed_by) that add up to `owed` exactly, person by person.
fn items_ok(d: &BTreeMap<String, Value>, owed: &[(String, i64)]) -> bool {
    let Some(v) = d.get("items") else { return true };
    let Some(items) = v.as_array() else { return false };
    if items.is_empty() || items.len() > ITEMS_MAX {
        return false;
    }
    let mut total: BTreeMap<&str, i64> = BTreeMap::new();
    for it in items {
        let Some(pair) = it.as_array() else { return false };
        if pair.len() != 2 {
            return false;
        }
        let Some(label) = pair[0].as_str() else { return false };
        if !(1..=ITEM_LABEL_MAX).contains(&label.chars().count()) {
            return false;
        }
        let Some(side) = parse_side(&pair[1]) else { return false };
        for (name, a) in side {
            let Some(name) = owed.iter().find(|(n, _)| *n == name).map(|(n, _)| n.as_str()) else { return false };
            *total.entry(name).or_insert(0) += a;
        }
    }
    total.len() == owed.len() && owed.iter().all(|(n, a)| total.get(n.as_str()) == Some(a))
}

/// v1.5: "YYYY-MM-DD" -> days since 1970-01-01, or None. Exactly that shape (ASCII digits),
/// and a real day of the proleptic Gregorian calendar. Matches day_number in ledger_sim.py.
pub fn day_number(text: &str) -> Option<i64> {
    let b = text.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
        return None;
    }
    let digits = |r: std::ops::Range<usize>| -> Option<i64> {
        b[r].iter().try_fold(0i64, |n, c| c.is_ascii_digit().then(|| n * 10 + (c - b'0') as i64))
    };
    let (mut y, m, d) = (digits(0..4)?, digits(5..7)?, digits(8..10)?);
    if !(1..=12).contains(&m) || d < 1 {
        return None;
    }
    let leap = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0);
    let days_in = [31, if leap { 29 } else { 28 }, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][(m - 1) as usize];
    if d > days_in {
        return None;
    }
    // days from civil (Howard Hinnant); y >= 0 here, so plain division is floor division
    if m <= 2 {
        y -= 1;
    }
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    Some(era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468)
}

/// v1.5 date_ok: absent, or a real day from DATE_FLOOR to the entry's UTC day + 1. Reads only
/// the entry, so an old dated expense can still be edited years later.
fn date_ok(d: &BTreeMap<String, Value>, time: i64) -> bool {
    let Some(v) = d.get("date") else { return true };
    let Some(n) = v.as_str().and_then(day_number) else { return false };
    let today = time.div_euclid(DAY_MS);
    day_number(DATE_FLOOR).is_some_and(|floor| floor <= n) && n <= today + 1
}

fn is_amt(v: Option<&Value>) -> bool {
    matches!(v.and_then(Value::as_i64), Some(n) if n > 0 && n <= MAX_AMOUNT)
}

fn sorted_unique_hex(xs: &[String]) -> bool {
    let mut sorted = xs.to_vec();
    sorted.sort();
    sorted.dedup();
    sorted.len() == xs.len() && xs.iter().all(|s| is_hex64(s)) && xs.windows(2).all(|w| w[0] < w[1])
}

/// Parses a [[name, amount], ...] side of an EXPENSE/CORRECT into pairs,
/// matching shape_ok's checks (non-empty, names already in sorted order with no
/// repeats, each amount valid).
fn parse_side(v: &Value) -> Option<Vec<(String, i64)>> {
    let arr = v.as_array()?;
    if arr.is_empty() {
        return None;
    }
    let mut out = Vec::with_capacity(arr.len());
    for item in arr {
        let pair = item.as_array()?;
        if pair.len() != 2 {
            return None;
        }
        let name = pair[0].as_str()?.to_string();
        if !is_amt(Some(&pair[1])) {
            return None;
        }
        out.push((name, pair[1].as_i64()?));
    }
    // who == sorted(set(who)): strictly increasing, in the order given.
    if !out.windows(2).all(|w| w[0].0 < w[1].0) {
        return None;
    }
    Some(out)
}

fn names_in(e: &Entry) -> HashSet<String> {
    let mut out = HashSet::new();
    match e.kind.as_str() {
        "EXPENSE" | "CORRECT" => {
            for key in ["paid_by", "owed_by"] {
                if let Some(side) = e.data.get(key).and_then(parse_side) {
                    out.extend(side.into_iter().map(|(n, _)| n));
                }
            }
        }
        "PAY" | "CORRECT_PAY" => {
            if let Some(f) = e.data.get("from").and_then(Value::as_str) {
                out.insert(f.to_string());
            }
            if let Some(t) = e.data.get("to").and_then(Value::as_str) {
                out.insert(t.to_string());
            }
        }
        _ => {}
    }
    out
}

pub fn shape_ok_full(e: &Entry) -> bool {
    if !is_hex64(&e.author) {
        return false;
    }
    if !sorted_unique_hex(&e.seen) || !sorted_unique_hex(&e.prev) {
        return false;
    }
    let d = &e.data;
    match e.kind.as_str() {
        "ADD_AGENT" => {
            d.len() == 3
                && d.get("member").and_then(Value::as_str).is_some()
                && d.get("key").and_then(Value::as_str).is_some_and(is_hex64)
                && is_amt(d.get("cap"))
        }
        "ADD_MEMBER" | "ADD_DEVICE" => {
            d.len() == 2
                && d.get("member").and_then(Value::as_str).is_some()
                && d.get("key").and_then(Value::as_str).is_some_and(is_hex64)
        }
        "VOID" | "VOID_PAY" | "VOID_NOTE" => d.is_empty(),
        "REMOVE_MEMBER" | "ADD_GHOST" => d.len() == 1 && d.get("member").and_then(Value::as_str).is_some(),
        "ASSIGN_GHOST" => {
            d.len() == 2 && d.get("member").and_then(Value::as_str).is_some() && d.get("to").and_then(Value::as_str).is_some()
        }
        "NOTE" => d.len() == 1 && d.get("text").and_then(Value::as_str).is_some_and(|t| (1..=NOTE_TEXT_MAX).contains(&t.chars().count())),
        "EXPENSE" | "CORRECT" => {
            if !keys_are_with(d, &["paid_by", "owed_by"], &["note", "items", "date"]) || !note_ok(d) || !date_ok(d, e.time) {
                return false;
            }
            let (Some(paid), Some(owed)) = (
                d.get("paid_by").and_then(parse_side),
                d.get("owed_by").and_then(parse_side),
            ) else {
                return false;
            };
            let a: i64 = paid.iter().map(|(_, v)| v).sum();
            let b: i64 = owed.iter().map(|(_, v)| v).sum();
            a == b && a <= MAX_AMOUNT && items_ok(d, &owed)
        }
        "PAY" | "CORRECT_PAY" => {
            keys_are(d, &["from", "to", "amount"])
                && note_ok(d)
                && d.get("from").and_then(Value::as_str).is_some()
                && d.get("to").and_then(Value::as_str).is_some()
                && d.get("from") != d.get("to")
                && is_amt(d.get("amount"))
        }
        _ => false,
    }
}

impl Replica {
    pub fn new(creator_pk: impl Into<String>, creator_name: impl Into<String>, group: impl Into<String>) -> Self {
        Replica {
            group: group.into(),
            creator_pk: creator_pk.into(),
            creator_name: creator_name.into(),
            log: Vec::new(),
            index: HashMap::new(),
            anc: Vec::new(),
            depth: Vec::new(),
            tips: BTreeSet::new(),
            objs: HashMap::new(),
            people: BTreeMap::new(),
            waiting: HashMap::new(),
            wanted: HashMap::new(),
            fresh: Vec::new(),
            newer: BTreeSet::new(),
        }
    }

    pub fn store_ids(&self) -> HashSet<String> {
        self.index.keys().cloned().collect()
    }

    pub fn get(&self, id: &str) -> Option<&Envelope> {
        self.index.get(id).map(|i| &self.log[*i as usize])
    }

    /// Every stored entry, parents before children (sorted by ancestor count, which
    /// is a topological order), so a peer can store them without queueing.
    pub fn envelopes(&self) -> Vec<&Envelope> {
        self.in_order((0..self.log.len() as u32).collect())
    }

    fn in_order(&self, mut ids: Vec<u32>) -> Vec<&Envelope> {
        ids.sort_by(|a, b| (self.depth[*a as usize], self.id(*a)).cmp(&(self.depth[*b as usize], self.id(*b))));
        ids.into_iter().map(|i| &self.log[i as usize]).collect()
    }

    fn id(&self, i: u32) -> &str {
        &self.log[i as usize].id
    }

    fn entry(&self, i: u32) -> &Entry {
        &self.log[i as usize].entry
    }

    pub fn group(&self) -> &str {
        &self.group
    }

    pub fn creator(&self) -> (&str, &str) {
        (&self.creator_pk, &self.creator_name)
    }

    /// Heads of the whole store, sorted: two replicas with the same heads hold the same history.
    pub fn heads_all(&self) -> Vec<String> {
        self.tips.iter().cloned().collect()
    }

    /// What a phone holds that has the entries `ids`, and wrote what's signed with `keys`: those,
    /// and everything they were made on top of (a phone can't have an entry without that).
    /// Entries not stored here are left out.
    pub fn held<'a>(&self, keys: &HashSet<&str>, ids: impl IntoIterator<Item = &'a str>) -> Held {
        let mut held = Bits::default();
        let named = ids.into_iter().filter_map(|id| self.index.get(id).copied());
        // (newest first: someone's latest entry covers most of what they wrote before it)
        let wrote = (0..self.log.len() as u32).rev().filter(|i| keys.contains(self.entry(*i).author.as_str()));
        for i in named.chain(wrote) {
            if !held.has(i) {
                held.join(&self.anc[i as usize]);
                held.add(i);
            }
        }
        Held(held)
    }

    pub fn holds(&self, held: &Held, id: &str) -> bool {
        self.index.get(id).is_some_and(|i| held.0.has(*i))
    }

    /// The entries of `held` that nothing else in it has seen: enough to work it out again from.
    pub fn held_heads(&self, held: &Held) -> Vec<String> {
        let (mut heads, mut covered) = (Vec::new(), Bits::default());
        for i in (0..self.log.len() as u32).rev().filter(|i| held.0.has(*i)) {
            if !covered.has(i) {
                covered.join(&self.anc[i as usize]);
                heads.push(self.id(i).to_string());
            }
        }
        heads.sort();
        heads
    }

    pub fn take_fresh(&mut self) -> Vec<String> {
        std::mem::take(&mut self.fresh)
    }

    pub fn waiting_count(&self) -> usize {
        self.waiting.len()
    }

    /// Keys of members whose phones run a newer version than this one (see `newer`).
    pub fn newer_authors(&self) -> Vec<String> {
        self.newer.iter().cloned().collect()
    }

    /// Every known device/agent key -> person name (the simulator's members(store)).
    pub fn member_keys(&self) -> HashMap<String, String> {
        self.members(None)
    }

    /// AI agent keys -> cap, over the whole store.
    pub fn agent_keys(&self) -> HashMap<String, i64> {
        self.agents(None)
    }

    /// Each object's current heads (sorted by id) — what state() reads balances from.
    pub fn object_heads(&self) -> BTreeMap<String, Vec<&Envelope>> {
        self.objs
            .iter()
            .map(|(obj, ids)| (obj.clone(), self.heads(ids).into_iter().map(|i| &self.log[i as usize]).collect()))
            .collect()
    }

    /// Every entry ever made on one object, oldest first (topological order).
    pub fn object_history(&self, obj: &str) -> Vec<&Envelope> {
        self.in_order(self.objs.get(obj).cloned().unwrap_or_default())
    }

    /// The entries of `ids` that no other one of them has seen, sorted by entry id.
    fn heads(&self, ids: &[u32]) -> Vec<u32> {
        let mut out: Vec<u32> = ids.iter().copied().filter(|i| !ids.iter().any(|j| self.anc[*j as usize].has(*i))).collect();
        out.sort_by(|a, b| self.id(*a).cmp(self.id(*b)));
        out
    }

    /// The entries about who is in the group, within `seen`, in id order.
    fn people_in<'a>(&'a self, seen: Seen<'a>) -> impl Iterator<Item = &'a Entry> {
        self.people.values().filter(move |i| seen.is_none_or(|s| s.has(**i))).map(|i| self.entry(*i))
    }

    fn members(&self, seen: Seen) -> HashMap<String, String> {
        let mut m = HashMap::new();
        m.insert(self.creator_pk.clone(), self.creator_name.clone());
        for e in self.people_in(seen).filter(|e| MEMBERSHIP.contains(&e.kind.as_str())) {
            if let (Some(member), Some(key)) = (e.data.get("member").and_then(Value::as_str), e.data.get("key").and_then(Value::as_str)) {
                // two members claiming one key at the same time: the smallest entry id wins,
                // so every phone agrees whose it is
                m.entry(key.to_string()).or_insert_with(|| member.to_string());
            }
        }
        m
    }

    fn agents(&self, seen: Seen) -> HashMap<String, i64> {
        let mut ag = HashMap::new();
        for e in self.people_in(seen).filter(|e| e.kind == "ADD_AGENT") {
            if let (Some(key), Some(cap)) = (e.data.get("key").and_then(Value::as_str), e.data.get("cap").and_then(Value::as_i64)) {
                ag.entry(key.to_string()).or_insert(cap);
            }
        }
        ag
    }

    /// v1.3: people the creator removed, as seen from this history.
    fn removed(&self, seen: Seen) -> HashSet<String> {
        self.people_in(seen)
            .filter(|e| e.kind == "REMOVE_MEMBER")
            .filter_map(|e| e.data.get("member").and_then(Value::as_str).map(str::to_string))
            .collect()
    }

    /// Removed people over the whole store (for the app).
    pub fn removed_members(&self) -> HashSet<String> {
        self.removed(None)
    }

    /// v1.4: ghost name -> the member it was assigned to (None while unassigned). If a forked
    /// creator key assigned one ghost twice, the smallest entry id wins, as in the simulator.
    fn ghosts(&self, seen: Seen) -> BTreeMap<String, Option<String>> {
        let mut g: BTreeMap<String, Option<String>> = BTreeMap::new();
        for e in self.people_in(seen).filter(|e| e.kind == "ADD_GHOST") {
            if let Some(m) = e.data.get("member").and_then(Value::as_str) {
                g.entry(m.to_string()).or_insert(None);
            }
        }
        if g.is_empty() {
            return g;
        }
        for e in self.people_in(seen) {
            let m = e.data.get("member").and_then(Value::as_str);
            // ASSIGN_GHOST hands a ghost to a member; ADD_MEMBER under a ghost's name claims it
            let to = match e.kind.as_str() {
                "ASSIGN_GHOST" => e.data.get("to").and_then(Value::as_str),
                "ADD_MEMBER" => m,
                _ => None,
            };
            if let (Some(m), Some(to)) = (m, to) {
                if let Some(slot) = g.get_mut(m) {
                    if slot.is_none() {
                        *slot = Some(to.to_string());
                    }
                }
            }
        }
        g
    }

    /// Ghosts over the whole store (for the app): name -> assigned member, if any.
    pub fn ghost_members(&self) -> BTreeMap<String, Option<String>> {
        self.ghosts(None)
    }

    /// v1.4: the names a person acts for: their own, ghosts assigned to them, and (for the
    /// creator) every ghost not yet assigned.
    fn speaks(&self, who: &str, gh: &BTreeMap<String, Option<String>>) -> HashSet<String> {
        let mut out: HashSet<String> = HashSet::from([who.to_string()]);
        for (n, to) in gh {
            let mine = match to {
                Some(t) => t == who,
                None => who == self.creator_name,
            };
            if mine {
                out.insert(n.clone());
            }
        }
        out
    }

    /// Everyone named by entry `i`, or (for a VOID, which names no one) by what it voided.
    fn involved(&self, i: u32) -> HashSet<String> {
        let (mut out, mut todo, mut done) = (HashSet::new(), vec![i], HashSet::new());
        while let Some(i) = todo.pop() {
            if !done.insert(i) {
                continue;
            }
            let e = self.entry(i);
            if e.kind == "VOID" {
                todo.extend(e.prev.iter().map(|p| self.index[p]));
            } else {
                out.extend(names_in(e));
            }
        }
        out
    }

    /// The entry an edit of a payment or note goes back to (the PAY, the NOTE).
    fn original<'a>(&'a self, edit: &'a Entry, kind: &str) -> &'a Entry {
        let mut o = edit;
        while o.kind != kind {
            o = self.entry(self.index[&o.prev[0]]);
        }
        o
    }

    fn allowed(&self, e: &Entry, anc: &Bits) -> bool {
        let mem = self.members(Some(anc));
        let Some(who) = mem.get(&e.author).cloned() else {
            return false;
        };
        let gone = self.removed(Some(anc));
        if gone.contains(&who) {
            return false; // v1.3: removed people write nothing
        }
        let gh = self.ghosts(Some(anc));
        // a claimed ghost (assigned to itself) keeps its name in use
        let assigned: HashSet<String> = gh.iter().filter(|(n, to)| to.as_ref().is_some_and(|t| t != *n)).map(|(n, _)| n.clone()).collect();
        let acts = self.speaks(&who, &gh);
        let names = names_in(e);
        let names_gone = names.iter().any(|n| gone.contains(n));
        let names_assigned = names.iter().any(|n| assigned.contains(n));
        if !names.iter().all(|n| mem.values().any(|v| v == n) || gh.contains_key(n)) {
            return false;
        }
        let obj_ids: Vec<u32> = self.objs.get(&e.obj).into_iter().flatten().copied().filter(|i| anc.has(*i)).collect();
        let heads = self.heads(&obj_ids);
        if !heads.iter().map(|i| self.id(*i)).eq(e.prev.iter().map(String::as_str)) {
            return false;
        }
        let old: Vec<&Entry> = heads.iter().map(|i| self.entry(*i)).collect();

        let ag = self.agents(Some(anc));
        if let Some(cap) = ag.get(&e.author) {
            // Scoped AI agent key (v1.1): may only create an expense its owner
            // paid, or a payment its owner is party to, up to the cap. Never
            // corrects, voids, or adds keys — whatever the model was fooled into.
            return match e.kind.as_str() {
                "EXPENSE" => {
                    let Some(paid) = e.data.get("paid_by").and_then(parse_side) else {
                        return false;
                    };
                    old.is_empty()
                        && paid.iter().any(|(p, _)| *p == who)
                        && paid.iter().map(|(_, v)| v).sum::<i64>() <= *cap
                        && !names_gone
                        && !names_assigned
                }
                "PAY" => {
                    let from = e.data.get("from").and_then(Value::as_str);
                    let to = e.data.get("to").and_then(Value::as_str);
                    let amount = e.data.get("amount").and_then(Value::as_i64).unwrap_or(0);
                    old.is_empty() && (Some(who.as_str()) == from || Some(who.as_str()) == to) && amount <= *cap && !names_assigned
                }
                _ => false,
            };
        }

        match e.kind.as_str() {
            "ADD_AGENT" => {
                old.is_empty()
                    && Some(who.as_str()) == e.data.get("member").and_then(Value::as_str)
                    && !mem.contains_key(e.data.get("key").and_then(Value::as_str).unwrap_or(""))
            }
            "ADD_MEMBER" => {
                let d = &e.data;
                let key = d.get("key").and_then(Value::as_str).unwrap_or("");
                let member = d.get("member").and_then(Value::as_str).unwrap_or("");
                e.author == self.creator_pk
                    && old.is_empty()
                    && !mem.contains_key(key)
                    && !mem.values().any(|v| v == member)
                    && gh.get(member).is_none_or(Option::is_none) // fresh, or an unassigned ghost's name (claims it)
            }
            "ADD_DEVICE" => {
                old.is_empty()
                    && Some(who.as_str()) == e.data.get("member").and_then(Value::as_str)
                    && !mem.contains_key(e.data.get("key").and_then(Value::as_str).unwrap_or(""))
            }
            "REMOVE_MEMBER" => {
                let m = e.data.get("member").and_then(Value::as_str).unwrap_or("");
                e.author == self.creator_pk && old.is_empty() && mem.values().any(|v| v == m) && m != self.creator_name && !gone.contains(m)
            }
            "ADD_GHOST" => {
                // v1.4: the creator adds someone without a key
                let m = e.data.get("member").and_then(Value::as_str).unwrap_or("");
                e.author == self.creator_pk && old.is_empty() && !mem.values().any(|v| v == m) && !gh.contains_key(m)
            }
            "ASSIGN_GHOST" => {
                // ...and later hands them, once, to a real member who hasn't been removed
                let m = e.data.get("member").and_then(Value::as_str).unwrap_or("");
                let to = e.data.get("to").and_then(Value::as_str).unwrap_or("");
                e.author == self.creator_pk
                    && old.is_empty()
                    && gh.get(m).is_some_and(Option::is_none)
                    && mem.values().any(|v| v == to)
                    && !gone.contains(to)
            }
            "NOTE" => old.is_empty(),
            "VOID_NOTE" => {
                if old.is_empty() || old.iter().any(|o| !NOTES.contains(&o.kind.as_str())) {
                    return false;
                }
                // only the author of the NOTE itself (as a person) takes it down
                mem.get(&self.original(old[0], "NOTE").author).is_some_and(|p| *p == who)
            }
            "CORRECT" => {
                self.objection_lock_ok(&e.obj, anc, &mem, &who, &names)
                    && self.allowed_edit(e, &acts, &old, &names, &gone, &assigned)
            }
            "VOID" => self.allowed_edit(e, &acts, &old, &names, &gone, &assigned),
            "EXPENSE" => old.is_empty() && !names_gone && !names_assigned,
            "PAY" => {
                let from = e.data.get("from").and_then(Value::as_str).unwrap_or("");
                let to = e.data.get("to").and_then(Value::as_str).unwrap_or("");
                old.is_empty() && (acts.contains(from) || acts.contains(to)) && !names_assigned
            }
            "CORRECT_PAY" => {
                self.objection_lock_ok(&e.obj, anc, &mem, &who, &names)
                    && self.allowed_pay_edit(e, &acts, &old)
            }
            "VOID_PAY" => self.allowed_pay_edit(e, &acts, &old),
            _ => false,
        }
    }

    /// Objection lock: a VOID/VOID_PAY by X anywhere in this object's history
    /// (as this entry saw it) means only X may name X again.
    fn objection_lock_ok(
        &self,
        obj: &str,
        anc: &Bits,
        mem: &HashMap<String, String>,
        who: &str,
        names: &HashSet<String>,
    ) -> bool {
        if let Some(obj_hist) = self.objs.get(obj) {
            for v in obj_hist.iter().filter(|v| anc.has(**v)) {
                let ve = self.entry(*v);
                if ve.kind == "VOID" || ve.kind == "VOID_PAY" {
                    if let Some(x) = mem.get(&ve.author) {
                        if x != who && names.contains(x) {
                            return false;
                        }
                    }
                }
            }
        }
        true
    }

    /// CORRECT/VOID: the author (or a ghost they speak for, v1.4) must be involved; v1.3: a
    /// removed person (v1.4: or an assigned ghost) may stay in an expense that already
    /// involved them, never be added to one.
    fn allowed_edit(
        &self,
        e: &Entry,
        acts: &HashSet<String>,
        old: &[&Entry],
        names: &HashSet<String>,
        gone: &HashSet<String>,
        assigned: &HashSet<String>,
    ) -> bool {
        if old.is_empty() || !old.iter().all(|o| EXP.contains(&o.kind.as_str())) {
            return false;
        }
        let mut involved: HashSet<String> = HashSet::new();
        for p in &e.prev {
            involved.extend(self.involved(self.index[p]));
        }
        acts.iter().any(|a| involved.contains(a))
            && names.iter().filter(|n| gone.contains(*n) || assigned.contains(*n)).all(|n| involved.contains(n))
    }

    fn allowed_pay_edit(&self, e: &Entry, acts: &HashSet<String>, old: &[&Entry]) -> bool {
        if old.is_empty() || old.iter().any(|o| !PAYK.contains(&o.kind.as_str())) {
            return false;
        }
        // the original PAY fixes the (from, to) pair
        let o = self.original(old[0], "PAY");
        let pair_from = o.data.get("from").and_then(Value::as_str);
        let pair_to = o.data.get("to").and_then(Value::as_str);
        if e.kind == "CORRECT_PAY" {
            let ef = e.data.get("from").and_then(Value::as_str);
            let et = e.data.get("to").and_then(Value::as_str);
            if (ef, et) != (pair_from, pair_to) {
                return false;
            }
        }
        pair_from.is_some_and(|f| acts.contains(f)) || pair_to.is_some_and(|t| acts.contains(t))
    }

    /// Submits a received entry (with id/sig). Anything that was waiting for it, and for
    /// what that lets in, is tried again.
    pub fn receive(&mut self, env: Envelope) -> ReceiveResult {
        let id = env.id.clone();
        let result = self.one(env);
        let mut arrived = if result == ReceiveResult::Stored { vec![id] } else { vec![] };
        while let Some(id) = arrived.pop() {
            for w in self.wanted.remove(&id).unwrap_or_default() {
                let Some(env) = self.waiting.remove(&w) else { continue };
                if self.one(env) == ReceiveResult::Stored {
                    arrived.push(w);
                }
            }
        }
        result
    }

    fn one(&mut self, env: Envelope) -> ReceiveResult {
        if self.index.contains_key(&env.id) {
            return ReceiveResult::Known;
        }
        let signed = env.entry.group == self.group
            && is_hex64(&env.entry.author)
            && entry_id(&env.entry).map(|h| h == env.id).unwrap_or(false)
            && verify(&env.entry.author, &env.id, &env.sig).unwrap_or(false);
        if !signed {
            return ReceiveResult::Rejected;
        }
        if !shape_ok_full(&env.entry) {
            // genuinely signed by a member, in a shape from a newer version: say so
            if from_newer_version(&env.entry) && self.member_keys().contains_key(&env.entry.author) {
                self.newer.insert(env.entry.author.clone());
            }
            return ReceiveResult::Rejected;
        }
        if let Some(missing) = env.entry.seen.iter().chain(env.entry.prev.iter()).find(|p| !self.index.contains_key(*p)).cloned() {
            let mine = self.waiting.values().filter(|w| w.entry.author == env.entry.author).count();
            if !self.waiting.contains_key(&env.id) && mine < PER_AUTHOR_CAP && self.waiting.len() < GLOBAL_CAP {
                self.wanted.entry(missing).or_default().push(env.id.clone());
                self.waiting.insert(env.id.clone(), env);
            }
            return ReceiveResult::Waiting;
        }
        let anc = self.ancestors(&env.entry.seen);
        if !env.entry.prev.iter().all(|p| anc.has(self.index[p])) || !self.allowed(&env.entry, &anc) {
            return ReceiveResult::Rejected;
        }
        let i = self.log.len() as u32;
        for p in &env.entry.seen {
            self.tips.remove(p);
        }
        self.tips.insert(env.id.clone());
        self.objs.entry(env.entry.obj.clone()).or_default().push(i);
        let kind = env.entry.kind.as_str();
        if MEMBERSHIP.contains(&kind) || GHOSTS.contains(&kind) || kind == "REMOVE_MEMBER" {
            self.people.insert(env.id.clone(), i);
        }
        self.depth.push(anc.count());
        self.anc.push(anc);
        self.fresh.push(env.id.clone());
        self.index.insert(env.id.clone(), i);
        self.log.push(env);
        ReceiveResult::Stored
    }

    /// Every entry `seen` points to, and all of theirs. Each one must be stored.
    fn ancestors(&self, seen: &[String]) -> Bits {
        let mut anc = Bits::default();
        for p in seen {
            let i = self.index[p];
            // (an ancestor of one already taken in brings nothing new)
            if !anc.has(i) {
                anc.join(&self.anc[i as usize]);
                anc.add(i);
            }
        }
        anc
    }

    /// Whether [`receive`](Self::receive) would store this entry now, without storing it: for
    /// asking "may I change this?" with an entry from [`make`](Self::make) before offering to.
    /// The same checks, except that an entry still waiting for others counts as a no.
    pub fn would_accept(&self, env: &Envelope) -> bool {
        let e = &env.entry;
        !self.index.contains_key(&env.id)
            && e.group == self.group
            && is_hex64(&e.author)
            && entry_id(e).map(|h| h == env.id).unwrap_or(false)
            && verify(&e.author, &env.id, &env.sig).unwrap_or(false)
            && shape_ok_full(e)
            && e.seen.iter().chain(e.prev.iter()).all(|p| self.index.contains_key(p))
            && {
                let anc = self.ancestors(&e.seen);
                e.prev.iter().all(|p| anc.has(self.index[p])) && self.allowed(e, &anc)
            }
    }

    /// Builds and signs a new entry: seen = heads of the whole store, prev =
    /// heads of this object's history. Mirrors Replica.make in the simulator.
    pub fn make(
        &self,
        signing_key: &ed25519_dalek::SigningKey,
        author_pk: &str,
        kind: &str,
        obj: &str,
        data: BTreeMap<String, Value>,
        time: i64,
    ) -> Envelope {
        let seen = self.heads_all();
        let prev: Vec<String> = self.heads(self.objs.get(obj).map_or(&[], Vec::as_slice)).into_iter().map(|i| self.id(i).to_string()).collect();
        let entry = Entry {
            group: self.group.clone(),
            author: author_pk.to_string(),
            seen,
            prev,
            kind: kind.to_string(),
            obj: obj.to_string(),
            data,
            time,
        };
        let id = entry_id(&entry).expect("encode entry");
        let sig = crate::sign(signing_key, &id).expect("sign entry");
        Envelope { entry, id, sig }
    }

    /// Current balances, quarantined conflicts and flagged duplicate payments.
    pub fn state(&self) -> State {
        let mem = self.members(None);
        let gh = self.ghosts(None);
        // v1.4: an assigned ghost's money is its member's
        let own = |p: &str| -> String { gh.get(p).cloned().flatten().unwrap_or_else(|| p.to_string()) };
        let mut net: BTreeMap<String, i64> = mem.values().map(|n| (n.clone(), 0)).collect();
        for (n, to) in &gh {
            if to.is_none() {
                net.insert(n.clone(), 0);
            }
        }
        let mut conflicts = Vec::new();
        // (from, to, amount) -> (obj, its earliest PAY); v1.2: the note is not part of the
        // duplicate check
        let mut pays: HashMap<(String, String, i64), Vec<(String, u32)>> = HashMap::new();

        for (obj, ids) in &self.objs {
            let heads = self.heads(ids);
            let head_entries: Vec<&Envelope> = heads.iter().map(|i| &self.log[*i as usize]).collect();
            let t = head_entries[0].entry.kind.clone();
            if MEMBERSHIP.contains(&t.as_str()) || NOTES.contains(&t.as_str()) || GHOSTS.contains(&t.as_str()) || t == "REMOVE_MEMBER" {
                continue;
            }
            let first = &head_entries[0].entry;
            if head_entries.iter().any(|e| e.entry.kind != first.kind || e.entry.data != first.data) {
                conflicts.push(obj.clone());
                continue;
            }
            if t == "VOID" || t == "VOID_PAY" {
                continue;
            }
            let d = &head_entries[0].entry.data;
            if EXP.contains(&t.as_str()) {
                if let Some(paid) = d.get("paid_by").and_then(parse_side) {
                    for (p, v) in paid {
                        *net.entry(own(&p)).or_insert(0) += v;
                    }
                }
                if let Some(owed) = d.get("owed_by").and_then(parse_side) {
                    for (p, v) in owed {
                        *net.entry(own(&p)).or_insert(0) -= v;
                    }
                }
            } else {
                let from = d.get("from").and_then(Value::as_str).unwrap_or("").to_string();
                let to = d.get("to").and_then(Value::as_str).unwrap_or("").to_string();
                let amount = d.get("amount").and_then(Value::as_i64).unwrap_or(0);
                *net.entry(own(&from)).or_insert(0) += amount;
                *net.entry(own(&to)).or_insert(0) -= amount;
                let original = ids.iter().copied().filter(|i| self.entry(*i).kind == "PAY").min_by(|a, b| self.id(*a).cmp(self.id(*b)));
                if let Some(i) = original {
                    pays.entry((from, to, amount)).or_default().push((obj.clone(), i));
                }
            }
        }

        let mut duplicates = Vec::new();
        for same in pays.values() {
            for (n, (o1, i1)) in same.iter().enumerate() {
                for (o2, i2) in &same[n + 1..] {
                    if !self.anc[*i2 as usize].has(*i1) && !self.anc[*i1 as usize].has(*i2) {
                        let mut pair = [o1.clone(), o2.clone()];
                        pair.sort();
                        duplicates.push(pair);
                    }
                }
            }
        }
        duplicates.sort();
        conflicts.sort();

        State {
            net,
            conflicts,
            duplicates,
        }
    }
}

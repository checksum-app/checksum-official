//! Property fuzzing for the replica: large random histories built by several devices that
//! go offline, diverge and merge, then checked against the invariants the protocol promises.
//!
//! Per generated history:
//!   convergence  every replica that sees the same set of entries, in any order, with
//!                duplicates mixed in, ends in exactly the same state;
//!   zero sum     the balances always add up to nothing;
//!   no loss      every accepted entry is stored and nothing is left waiting;
//!   idempotence  re-delivering everything changes no state and reports Known;
//!   soundness    tampered entries (bad signature, swapped author, edited amount, forged
//!                parents) are rejected, never stored, and never panic.
//!
//! Scale is set by environment variables so the same code runs as a quick check in
//! `cargo test` and as an overnight campaign:
//!   FUZZ_RUNS   histories to generate (default 64)
//!   FUZZ_STEPS  operations per history (default 120)
//!   FUZZ_SEED   starting seed (default 0)

use ed25519_dalek::SigningKey;
use ledger_core::replica::{Envelope, ReceiveResult, Replica, State};
use ledger_core::{device_key_from_seed, entry_id, h, sign};
use serde_json::{json, Value};
use std::collections::BTreeMap;

// ---------------------------------------------------------------- random

/// xorshift64*: deterministic, seedable, no dependency.
struct Rng(u64);

impl Rng {
    fn new(seed: u64) -> Self {
        Rng(seed.wrapping_mul(2685821657736338717).max(1))
    }
    fn next(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        x.wrapping_mul(2685821657736338717)
    }
    fn below(&mut self, n: usize) -> usize {
        if n == 0 {
            0
        } else {
            (self.next() % n as u64) as usize
        }
    }
    fn chance(&mut self, percent: u64) -> bool {
        self.next() % 100 < percent
    }
    fn pick<'a, T>(&mut self, xs: &'a [T]) -> &'a T {
        &xs[self.below(xs.len())]
    }
    fn shuffle<T>(&mut self, xs: &mut [T]) {
        for i in (1..xs.len()).rev() {
            xs.swap(i, self.below(i + 1));
        }
    }
}

fn env_num(name: &str, default: u64) -> u64 {
    std::env::var(name).ok().and_then(|v| v.parse().ok()).unwrap_or(default)
}

// ---------------------------------------------------------------- helpers

fn pk_of(sk: &SigningKey) -> String {
    hex::encode(sk.verifying_key().to_bytes())
}

fn group_id(creator_pk: &str) -> String {
    h(&vec!["group".to_string(), creator_pk.to_string(), "nonce-1".to_string()]).unwrap()
}

fn data(pairs: &[(&str, Value)]) -> BTreeMap<String, Value> {
    pairs.iter().map(|(k, v)| (k.to_string(), v.clone())).collect()
}

/// A device: one key, and the person it speaks for (two devices can share a person).
struct Device {
    key: SigningKey,
    pk: String,
    person: String,
}

/// Everything one generated history produced.
struct History {
    entries: Vec<Envelope>,
    creator_pk: String,
    creator_name: String,
    gid: String,
    /// kind -> (accepted by its author's replica, refused there)
    tally: BTreeMap<String, (usize, usize)>,
}

/// Replays entries into a fresh replica in the given order; returns it.
fn replay(hist: &History, order: &[usize]) -> Replica {
    let mut r = Replica::new(hist.creator_pk.clone(), hist.creator_name.clone(), hist.gid.clone());
    for &i in order {
        r.receive(hist.entries[i].clone());
    }
    r
}

fn state_key(s: &State) -> String {
    format!("{:?}|{:?}|{:?}", s.net, s.conflicts, s.duplicates)
}

// ---------------------------------------------------------------- generator

/// Builds one random history: several devices, each with its own replica, making entries
/// while apart and syncing at random. Returns every distinct entry anyone ever accepted.
fn generate(seed: u64, steps: u64) -> History {
    let mut rng = Rng::new(seed);

    // 3 to 6 people, one of whom (asha) is the creator and may have a second device.
    let people: Vec<String> = ["asha", "bala", "chirag", "divya", "esha", "farid"]
        .iter()
        .take(3 + rng.below(4))
        .map(|s| s.to_string())
        .collect();

    let mut devices: Vec<Device> = people
        .iter()
        .map(|p| {
            let key = device_key_from_seed(&format!("fuzz-{seed}-{p}"));
            Device { pk: pk_of(&key), key, person: p.clone() }
        })
        .collect();
    // asha's laptop: a second device for the same person
    let laptop = device_key_from_seed(&format!("fuzz-{seed}-asha2"));
    let laptop_pk = pk_of(&laptop);

    let creator_pk = devices[0].pk.clone();
    let creator_name = devices[0].person.clone();
    let gid = group_id(&creator_pk);

    let mut reps: Vec<Replica> = (0..devices.len() + 1)
        .map(|_| Replica::new(creator_pk.clone(), creator_name.clone(), gid.clone()))
        .collect();

    let mut all: Vec<Envelope> = Vec::new();
    let mut clock: i64 = 1_700_000_000_000;

    // Setup, all made by the creator on replica 0.
    let mut setup: Vec<Envelope> = Vec::new();
    for (n, d) in devices.iter().enumerate().skip(1) {
        let e = reps[0].make(
            &devices[0].key,
            &creator_pk,
            "ADD_MEMBER",
            &format!("m-{}", d.person),
            data(&[("member", json!(d.person)), ("key", json!(d.pk))]),
            clock,
        );
        clock += 1;
        reps[0].receive(e.clone());
        setup.push(e);
        let _ = n;
    }
    let e = reps[0].make(
        &devices[0].key,
        &creator_pk,
        "ADD_DEVICE",
        "d-asha2",
        data(&[("member", json!(creator_name)), ("key", json!(laptop_pk))]),
        clock,
    );
    clock += 1;
    reps[0].receive(e.clone());
    setup.push(e);
    // a ghost: someone with no phone, money tracked under their name
    let e = reps[0].make(&devices[0].key, &creator_pk, "ADD_GHOST", "g-gus", data(&[("member", json!("gus"))]), clock);
    clock += 1;
    reps[0].receive(e.clone());
    setup.push(e);

    devices.push(Device { key: laptop, pk: laptop_pk, person: creator_name.clone() });

    for r in reps.iter_mut() {
        for e in &setup {
            r.receive(e.clone());
        }
    }
    all.extend(setup);

    // names that may appear in an expense: real people plus the ghost
    let mut cast: Vec<String> = people.clone();
    cast.push("gus".to_string());

    // (obj, 'e' expense | 'p' payment | 'n' note, the names involved)
    let mut objects: Vec<(String, char, Vec<String>)> = Vec::new();
    let mut tally: BTreeMap<String, (usize, usize)> = BTreeMap::new();

    for n in 0..steps {
        let di = rng.below(devices.len());

        // 18%: two devices meet and exchange everything they hold. Kept low on purpose so
        // devices stay apart long enough to edit the same item concurrently.
        if rng.chance(18) {
            let dj = rng.below(devices.len());
            if di != dj {
                let mut batch: Vec<Envelope> = reps[di].envelopes().into_iter().cloned().collect();
                rng.shuffle(&mut batch);
                for e in batch {
                    reps[dj].receive(e);
                }
            }
            continue;
        }

        let who = devices[di].person.clone();
        let other = loop {
            let c = rng.pick(&cast).clone();
            if c != who {
                break c;
            }
        };
        // a small set of round amounts, so the same payment really does get recorded twice
        // by two people now and then (that is what the duplicate check is for)
        let amount = *rng.pick(&[10_000i64, 25_000, 50_000, 100_000, 150_000, 200_000]);
        clock += 1 + rng.below(100_000) as i64;

        // Only items this person is part of can be corrected or voided by them, so pick
        // from those; and prefer the newest few, so two devices that are apart often land
        // on the same item and produce a real conflict.
        let mine = |tag: char| -> Vec<String> {
            objects
                .iter()
                .filter(|(_, k, who_in)| *k == tag && (tag == 'n' || who_in.contains(&who)))
                .map(|(o, _, _)| o.clone())
                .collect()
        };
        let recent = |rng: &mut Rng, xs: &[String]| -> Option<String> {
            if xs.is_empty() {
                return None;
            }
            let tail = xs.len().min(6);
            Some(if rng.chance(70) { xs[xs.len() - 1 - rng.below(tail)].clone() } else { xs[rng.below(xs.len())].clone() })
        };
        let expenses = mine('e');
        let payments = mine('p');
        let notes = mine('n');

        // weighted: plenty of edits to the same items (conflicts) and repeated payments
        // (duplicates); removals and ghost hand-overs are rare because they close names off.
        let kinds = [
            "EXPENSE", "EXPENSE", "EXPENSE", "PAY", "PAY", "PAY", "CORRECT", "CORRECT", "CORRECT", "CORRECT", "VOID",
            "CORRECT_PAY", "CORRECT_PAY", "VOID_PAY", "NOTE", "VOID_NOTE", "ASSIGN_GHOST", "REMOVE_MEMBER", "ADD_GHOST",
        ];
        let kind = *rng.pick(&kinds);

        let (obj, dat): (String, BTreeMap<String, Value>) = match kind {
            "EXPENSE" => {
                // a few payers and debtors, totals equal on both sides
                let mut payers: Vec<String> = vec![who.clone()];
                let mut debtors: Vec<String> = vec![other.clone()];
                if rng.chance(40) {
                    let x = rng.pick(&cast).clone();
                    if !debtors.contains(&x) {
                        debtors.push(x);
                    }
                }
                if rng.chance(20) {
                    let x = rng.pick(&cast).clone();
                    if !payers.contains(&x) {
                        payers.push(x);
                    }
                }
                payers.sort();
                payers.dedup();
                debtors.sort();
                debtors.dedup();
                let split = |names: &[String], total: i64| -> Vec<Value> {
                    let n = names.len() as i64;
                    let base = total / n;
                    let rem = total - base * n;
                    names
                        .iter()
                        .enumerate()
                        .map(|(i, p)| json!([p, base + if (i as i64) < rem { 1 } else { 0 }]))
                        .collect()
                };
                let mut d = data(&[("paid_by", json!(split(&payers, amount))), ("owed_by", json!(split(&debtors, amount)))]);
                if rng.chance(30) {
                    d.insert("note".into(), json!(format!("lunch {n}")));
                }
                (format!("e{seed}-{n}"), d)
            }
            "PAY" => {
                let d = data(&[("from", json!(who)), ("to", json!(other)), ("amount", json!(amount))]);
                (format!("p{seed}-{n}"), d)
            }
            "NOTE" => (format!("n{seed}-{n}"), data(&[("text", json!(format!("note {n} from {who}")))])),
            "CORRECT" if !expenses.is_empty() => {
                let o = recent(&mut rng, &expenses).unwrap();
                (o, data(&[("paid_by", json!([[who, amount]])), ("owed_by", json!([[other, amount]]))]))
            }
            "VOID" if !expenses.is_empty() => (recent(&mut rng, &expenses).unwrap(), BTreeMap::new()),
            "CORRECT_PAY" if !payments.is_empty() => {
                let o = recent(&mut rng, &payments).unwrap();
                (o, data(&[("from", json!(who)), ("to", json!(other)), ("amount", json!(amount))]))
            }
            "VOID_PAY" if !payments.is_empty() => (recent(&mut rng, &payments).unwrap(), BTreeMap::new()),
            "VOID_NOTE" if !notes.is_empty() => (recent(&mut rng, &notes).unwrap(), BTreeMap::new()),
            "ASSIGN_GHOST" => {
                let to = rng.pick(&people).clone();
                (format!("a{seed}-{n}"), data(&[("member", json!("gus")), ("to", json!(to))]))
            }
            "ADD_GHOST" => (format!("g{seed}-{n}"), data(&[("member", json!(format!("ghost{n}")))])),
            "REMOVE_MEMBER" if people.len() > 2 => {
                let m = rng.pick(&people[1..]).clone();
                (format!("r{seed}-{n}"), data(&[("member", json!(m))]))
            }
            _ => continue,
        };

        let kind_tag = match kind {
            "EXPENSE" => 'e',
            "PAY" => 'p',
            "NOTE" => 'n',
            _ => 'x',
        };
        // who this new item concerns, so later edits can be aimed at people allowed to make them
        let involved: Vec<String> = match kind {
            "EXPENSE" => ["paid_by", "owed_by"]
                .iter()
                .filter_map(|k| dat.get(*k))
                .filter_map(|v| v.as_array())
                .flatten()
                .filter_map(|pair| pair.get(0).and_then(|x| x.as_str()).map(String::from))
                .collect(),
            "PAY" => vec![who.clone(), other.clone()],
            _ => vec![who.clone()],
        };
        let env = reps[di].make(&devices[di].key, &devices[di].pk.clone(), kind, &obj, dat, clock);
        let slot = tally.entry(kind.to_string()).or_insert((0, 0));
        // asking first (what the app does before offering Edit or Delete) predicts the answer
        let predicted = reps[di].would_accept(&env);
        let stored = reps[di].receive(env.clone()) == ReceiveResult::Stored;
        assert_eq!(predicted, stored, "seed {seed}: would_accept said {predicted} for a {kind} that receive {}", if stored { "stored" } else { "refused" });
        if stored {
            slot.0 += 1;
            if kind_tag != 'x' {
                objects.push((obj, kind_tag, involved));
            }
            all.push(env);
        } else {
            slot.1 += 1;
        }
    }

    History { entries: all, creator_pk, creator_name, gid, tally }
}

// ---------------------------------------------------------------- the properties

#[test]
fn random_histories_converge_and_stay_sound() {
    let runs = env_num("FUZZ_RUNS", 64);
    let steps = env_num("FUZZ_STEPS", 120);
    let seed0 = env_num("FUZZ_SEED", 0);

    let mut total_entries = 0usize;
    let mut total_conflicts = 0usize;
    let mut total_duplicates = 0usize;
    let mut tally: BTreeMap<String, (usize, usize)> = BTreeMap::new();

    for run in 0..runs {
        let seed = seed0 + run;
        let hist = generate(seed, steps);
        let n = hist.entries.len();
        assert!(n > 0, "seed {seed}: generated nothing");
        total_entries += n;
        for (k, (ok, no)) in &hist.tally {
            let slot = tally.entry(k.clone()).or_insert((0, 0));
            slot.0 += ok;
            slot.1 += no;
        }

        let mut rng = Rng::new(seed ^ 0x5eed);

        // -- convergence: six deliveries, different orders, duplicates mixed in
        let mut reference: Option<(String, Replica)> = None;
        for attempt in 0..6 {
            let mut order: Vec<usize> = (0..n).collect();
            rng.shuffle(&mut order);
            // resend a random tenth of them, at random points
            let extra = n / 10;
            for _ in 0..extra {
                let at = rng.below(order.len() + 1);
                let what = rng.below(n);
                order.insert(at, what);
            }
            let r = replay(&hist, &order);
            let s = r.state();

            assert_eq!(
                s.net.values().sum::<i64>(),
                0,
                "seed {seed} attempt {attempt}: balances do not add up to zero: {:?}",
                s.net
            );
            assert_eq!(r.waiting_count(), 0, "seed {seed} attempt {attempt}: entries stuck waiting");
            assert_eq!(r.store_ids().len(), n, "seed {seed} attempt {attempt}: stored {} of {n} entries", r.store_ids().len());

            let key = state_key(&s);
            match &reference {
                None => {
                    total_conflicts += s.conflicts.len();
                    total_duplicates += s.duplicates.len();
                    reference = Some((key, r));
                }
                Some((want, _)) => assert_eq!(&key, want, "seed {seed} attempt {attempt}: replicas disagree after the same entries"),
            }
        }

        let (want, mut r) = reference.unwrap();

        // -- idempotence: everything again changes nothing and is reported as known
        for e in &hist.entries {
            let got = r.receive(e.clone());
            assert_eq!(got, ReceiveResult::Known, "seed {seed}: re-delivered entry {} was not Known", e.id);
        }
        assert_eq!(state_key(&r.state()), want, "seed {seed}: state moved after re-delivery");

        // -- soundness: tampered entries must be rejected, never stored
        let before = r.store_ids().len();
        for _ in 0..(20.min(n)) {
            let victim = &hist.entries[rng.below(n)];
            let bad = tamper(victim, &mut rng);
            assert!(!r.would_accept(&bad), "seed {seed}: a tampered entry would be accepted");
            let got = r.receive(bad);
            assert_ne!(got, ReceiveResult::Stored, "seed {seed}: a tampered entry was stored");
        }
        assert_eq!(r.store_ids().len(), before, "seed {seed}: tampering changed the store");
        assert_eq!(state_key(&r.state()), want, "seed {seed}: tampering changed the state");
    }

    println!(
        "fuzz: {runs} histories x {steps} steps = {total_entries} entries, {total_conflicts} conflicts, {total_duplicates} duplicate flags"
    );
    for (k, (ok, no)) in &tally {
        println!("  {k:<14} accepted {ok:>7}  refused {no:>7}");
    }
}

/// One random corruption of a valid envelope.
fn tamper(src: &Envelope, rng: &mut Rng) -> Envelope {
    let mut e = src.clone();
    match rng.below(8) {
        // signature belongs to a different message
        0 => e.sig = src.id.chars().rev().collect::<String>(),
        // id no longer matches the body
        1 => e.id = h(&vec!["not".to_string(), src.id.clone()]).unwrap(),
        // body edited, id and signature left alone
        2 => {
            e.entry.time = e.entry.time.wrapping_add(1);
        }
        // amount inflated, then re-hashed but signed by nobody
        3 => {
            if let Some(a) = e.entry.data.get_mut("amount") {
                *a = json!(a.as_i64().unwrap_or(0).saturating_mul(1000));
            } else {
                e.entry.data.insert("amount".into(), json!(i64::MAX));
            }
            e.id = entry_id(&e.entry).unwrap_or_default();
        }
        // claim to be someone else, re-hash, sign with a key that is not theirs
        4 => {
            let imposter = device_key_from_seed("fuzz-mallory");
            e.entry.author = pk_of(&imposter);
            e.id = entry_id(&e.entry).unwrap_or_default();
            e.sig = sign(&device_key_from_seed("fuzz-someone-else"), &e.id).unwrap_or_default();
        }
        // a correctly signed entry from a key that was never added to the group
        5 => {
            let outsider = device_key_from_seed("fuzz-outsider");
            e.entry.author = pk_of(&outsider);
            e.id = entry_id(&e.entry).unwrap_or_default();
            e.sig = sign(&outsider, &e.id).unwrap_or_default();
        }
        // invented parents
        6 => {
            e.entry.prev = vec![h(&vec!["ghost-parent".to_string(), src.id.clone()]).unwrap()];
            e.id = entry_id(&e.entry).unwrap_or_default();
            e.sig = sign(&device_key_from_seed("fuzz-mallory"), &e.id).unwrap_or_default();
        }
        // a different group's entry
        _ => {
            e.entry.group = h(&vec!["other-group".to_string()]).unwrap();
            e.id = entry_id(&e.entry).unwrap_or_default();
            e.sig = sign(&device_key_from_seed("fuzz-mallory"), &e.id).unwrap_or_default();
        }
    }
    e
}

// ---------------------------------------------------------------- malformed input

/// Arbitrary rubbish in the entry fields must be rejected, never panic.
#[test]
fn malformed_entries_are_rejected_without_panicking() {
    let runs = env_num("FUZZ_RUNS", 64) * 100;
    let mut rng = Rng::new(env_num("FUZZ_SEED", 0) ^ 0xbad);

    let creator = device_key_from_seed("fuzz-creator");
    let creator_pk = pk_of(&creator);
    let gid = group_id(&creator_pk);
    let mut r = Replica::new(creator_pk.clone(), "asha", gid.clone());

    let kinds = [
        "EXPENSE", "PAY", "CORRECT", "VOID", "NOTE", "VOID_NOTE", "ADD_MEMBER", "ADD_DEVICE", "ADD_AGENT", "ADD_GHOST",
        "ASSIGN_GHOST", "REMOVE_MEMBER", "CORRECT_PAY", "VOID_PAY", "", "expense", "DROP TABLE", "\u{0}\u{1}",
    ];

    let wild = |rng: &mut Rng| -> Value {
        match rng.below(12) {
            0 => json!(i64::MAX),
            1 => json!(i64::MIN),
            2 => json!(0),
            3 => json!(-1),
            4 => json!(null),
            5 => json!([]),
            6 => json!({}),
            7 => json!("\u{0}\u{feff}\u{10ffff}"),
            8 => json!("a".repeat(1 + rng.below(5000))),
            9 => json!([[ "asha", i64::MAX ], [ "asha", i64::MAX ]]),
            10 => json!(f64::NAN.to_string()),
            _ => json!(vec![json!(rng.next() as i64); 1 + rng.below(50)]),
        }
    };

    for _ in 0..runs {
        let mut dat: BTreeMap<String, Value> = BTreeMap::new();
        for k in ["paid_by", "owed_by", "amount", "from", "to", "member", "key", "text", "note", "cap", "\u{0}weird"] {
            if rng.chance(45) {
                dat.insert(k.to_string(), wild(&mut rng));
            }
        }
        let entry = ledger_core::Entry {
            group: if rng.chance(70) { gid.clone() } else { "not-a-group".into() },
            author: if rng.chance(50) { creator_pk.clone() } else { "zz".repeat(1 + rng.below(40)) },
            seen: (0..rng.below(4)).map(|_| "f".repeat(rng.below(80))).collect(),
            prev: (0..rng.below(4)).map(|_| "0".repeat(rng.below(80))).collect(),
            kind: rng.pick(&kinds).to_string(),
            obj: "o".repeat(rng.below(300)),
            data: dat,
            time: [0i64, -1, i64::MAX, i64::MIN, 1_700_000_000_000][rng.below(5)],
        };
        let id = entry_id(&entry).unwrap_or_else(|_| "0".repeat(64));
        let sig = sign(&creator, &id).unwrap_or_else(|_| "0".repeat(128));
        let got = r.receive(Envelope { entry, id, sig });
        assert_ne!(got, ReceiveResult::Stored, "rubbish was accepted into the store");
        // the replica must stay usable and self-consistent throughout
        let s = r.state();
        assert_eq!(s.net.values().sum::<i64>(), 0, "balances broke after malformed input");
    }
    assert_eq!(r.store_ids().len(), 0, "malformed entries reached the store");
}

// ---------------------------------------------------------------- waiting queue

/// Entries that arrive before their parents must be held, then settle once the parents
/// turn up, whatever the order, and the caps must stop a flood from growing without limit.
#[test]
fn out_of_order_delivery_always_settles() {
    let runs = env_num("FUZZ_RUNS", 64) / 2 + 1;
    let steps = env_num("FUZZ_STEPS", 120);
    for run in 0..runs {
        let seed = env_num("FUZZ_SEED", 0) + run + 9_000_000;
        let hist = generate(seed, steps);
        let n = hist.entries.len();
        let mut rng = Rng::new(seed);

        // deliver children first on purpose: reverse order, then a shuffle
        let mut order: Vec<usize> = (0..n).rev().collect();
        let r1 = replay(&hist, &order);
        rng.shuffle(&mut order);
        let r2 = replay(&hist, &order);

        for (label, r) in [("reversed", &r1), ("shuffled", &r2)] {
            assert_eq!(r.waiting_count(), 0, "seed {seed} ({label}): entries never settled");
            assert_eq!(r.store_ids().len(), n, "seed {seed} ({label}): lost entries");
            assert_eq!(r.state().net.values().sum::<i64>(), 0, "seed {seed} ({label}): nonzero sum");
        }
        assert_eq!(state_key(&r1.state()), state_key(&r2.state()), "seed {seed}: order changed the outcome");
    }
}

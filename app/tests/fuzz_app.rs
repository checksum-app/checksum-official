//! Fuzzing the whole app layer: real Ledgers with real databases, talking only through real
//! encrypted sync sessions and real updates files, driven by large random workloads.
//!
//! Three kinds of property are checked.
//!   Convergence   any number of phones (2..8), after any mixture of offline edits and
//!                 random meetings, end up showing exactly the same group, with balances
//!                 that add up to zero and nothing stuck waiting.
//!   Round trips   whatever one phone exports, another can import, idempotently; importing
//!                 the same thing twice changes nothing.
//!   Robustness    every byte string that can arrive from outside (QR codes, pasted text,
//!                 updates files, sync frames) is handled without panicking, however
//!                 malformed or hostile, and never corrupts the group.
//!
//! Scale comes from the environment, so this is both a quick check and a long campaign:
//!   FUZZ_RUNS   workloads to generate (default 24)
//!   FUZZ_STEPS  operations per workload (default 150)
//!   FUZZ_SEED   starting seed (default 0)

use dac::ledger::{Activity, GroupDetail, Share};
use dac::Ledger;
use std::sync::Arc;

// ---------------------------------------------------------------- random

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
    fn bytes(&mut self, n: usize) -> Vec<u8> {
        (0..n).map(|_| (self.next() >> 24) as u8).collect()
    }
    /// Random bytes, random length below `max`: one borrow, so it nests in expressions.
    fn blob(&mut self, max: usize) -> Vec<u8> {
        let n = self.below(max);
        self.bytes(n)
    }
}

fn env_num(name: &str, default: u64) -> u64 {
    std::env::var(name).ok().and_then(|v| v.parse().ok()).unwrap_or(default)
}

// ---------------------------------------------------------------- harness

fn mem() -> Arc<Ledger> {
    Ledger::open(":memory:".into()).unwrap()
}

fn share(name: &str, amount: i64) -> Share {
    Share { name: name.into(), amount }
}

/// A full sync between two phones over the real session protocol.
fn sync(initiator: &Arc<Ledger>, responder: &Arc<Ledger>, gid: &str) {
    let Ok(a) = initiator.clone().sync_initiator(gid.into()) else { return };
    let b = responder.clone().sync_responder();
    let (Ok(mut to_b), Ok(mut to_a)) = (a.start(), b.start()) else { return };
    for _ in 0..10_000 {
        for f in std::mem::take(&mut to_b) {
            assert!(f.len() <= 65535, "frame over the transport limit");
            match b.on_frame(f) {
                Ok(out) => to_a.extend(out),
                Err(_) => return,
            }
        }
        for f in std::mem::take(&mut to_a) {
            match a.on_frame(f) {
                Ok(out) => to_b.extend(out),
                Err(_) => return,
            }
        }
        if a.is_done() && b.is_done() && to_a.is_empty() && to_b.is_empty() {
            return;
        }
    }
    panic!("sync did not finish");
}

/// Everything about a group that every phone must agree on.
fn view(l: &Ledger, gid: &str) -> String {
    let d: GroupDetail = l.detail(gid.into()).unwrap();
    let mut members: Vec<String> = d
        .members
        .iter()
        .map(|m| format!("{}={}{}{}", m.name, m.net, if m.removed { " removed" } else { "" }, if m.ghost { " ghost" } else { "" }))
        .collect();
    members.sort();
    let mut items: Vec<String> = d
        .activity
        .iter()
        .map(|a: &Activity| {
            let side = |s: &[Share]| s.iter().map(|x| format!("{}:{}", x.name, x.amount)).collect::<Vec<_>>().join(",");
            format!(
                "{} {:?} {} [{}]->[{}] v{} c{} d{} {:?}",
                a.obj, a.kind, a.total, side(&a.paid_by), side(&a.owed_by), a.voided as u8, a.conflicted as u8, a.flagged_duplicate as u8, a.handed
            )
        })
        .collect();
    items.sort();
    let mut notes: Vec<String> = d.notes.iter().map(|n| format!("{}: {}", n.author, n.text)).collect();
    notes.sort();
    let mut ghosts: Vec<String> = d.ghosts.iter().map(|g| format!("{}->{:?}", g.name, g.assigned_to)).collect();
    ghosts.sort();
    format!("members {members:?}\nitems {items:?}\nnotes {notes:?}\nghosts {ghosts:?}\nconflicts {}", d.summary.conflicts)
}

/// Everyone meets everyone until nothing changes, then all must agree.
fn mesh(ps: &[Arc<Ledger>], gid: &str) {
    for _ in 0..3 {
        for i in 0..ps.len() {
            for j in 0..ps.len() {
                if i != j {
                    sync(&ps[i], &ps[j], gid);
                }
            }
        }
    }
    let v0 = view(&ps[0], gid);
    for (n, p) in ps.iter().enumerate().skip(1) {
        assert_eq!(view(p, gid), v0, "phone {n} disagrees with phone 0");
    }
    let d = ps[0].detail(gid.into()).unwrap();
    assert_eq!(d.members.iter().map(|m| m.net).sum::<i64>(), 0, "balances must add up to zero");
    for (n, p) in ps.iter().enumerate() {
        assert_eq!(p.detail(gid.into()).unwrap().waiting, 0, "phone {n} still has entries waiting");
    }
}

const NAMES: [&str; 8] = ["Asha", "Bala", "Chirag", "Dev", "Esha", "Farid", "Gita", "Hari"];

/// A group of `n` phones, all joined and in sync.
fn party(n: usize) -> (String, Vec<Arc<Ledger>>) {
    let ps: Vec<Arc<Ledger>> = (0..n).map(|_| mem()).collect();
    let gid = ps[0].create_group("Trip".into(), NAMES[0].into(), "INR".into()).unwrap();
    for (p, name) in ps[1..].iter().zip(NAMES[1..].iter()) {
        p.join_group(ps[0].invite_code(gid.clone()).unwrap(), (*name).into()).unwrap();
        ps[0].accept_member_card(p.member_card(gid.clone()).unwrap()).unwrap();
    }
    mesh(&ps, &gid);
    (gid, ps)
}

// ---------------------------------------------------------------- the big workload

#[test]
fn many_phones_under_random_load_always_converge() {
    let runs = env_num("FUZZ_RUNS", 24);
    let steps = env_num("FUZZ_STEPS", 150);
    let seed0 = env_num("FUZZ_SEED", 0);

    let (mut ops, mut syncs, mut conflicts, mut dups) = (0u64, 0u64, 0usize, 0usize);

    for run in 0..runs {
        let seed = seed0 + run;
        let mut rng = Rng::new(seed);
        let n = 2 + rng.below(7); // 2..8 phones
        let (gid, ps) = party(n);
        let cast: Vec<String> = NAMES[..n].iter().map(|s| s.to_string()).collect();

        let mut items: Vec<(String, char)> = Vec::new(); // (obj, 'e' | 'p' | 'n')
        let mut ghosts: Vec<String> = Vec::new();

        for step in 0..steps {
            let i = rng.below(n);
            let me = cast[i].clone();
            let p = &ps[i];

            // 22%: two phones meet
            if rng.chance(22) {
                let j = rng.below(n);
                if i != j {
                    sync(&ps[i], &ps[j], &gid);
                    syncs += 1;
                }
                continue;
            }

            let other = cast[rng.below(n)].clone();
            let amount = *[10_000i64, 25_000, 50_000, 100_000, 250_000].get(rng.below(5)).unwrap();
            ops += 1;

            // Any of these may legitimately fail (removed member, closed name, an item
            // this phone has not heard of yet). A failure must be a clean error, never a
            // panic, and must leave the group usable.
            match rng.below(10) {
                0..=2 => {
                    // an expense split over a random subset
                    let mut debtors: Vec<String> = cast.iter().filter(|_| rng.chance(60)).cloned().collect();
                    if debtors.is_empty() {
                        debtors.push(other.clone());
                    }
                    let each = amount / debtors.len() as i64;
                    let rem = amount - each * debtors.len() as i64;
                    let owed: Vec<Share> = debtors
                        .iter()
                        .enumerate()
                        .map(|(k, d)| share(d, each + if k == 0 { rem } else { 0 }))
                        .collect();
                    if let Ok(obj) = p.add_expense(gid.clone(), Some(format!("item {step}")), vec![share(&me, amount)], owed) {
                        items.push((obj, 'e'));
                    }
                }
                3..=4 => {
                    if me != other {
                        if let Ok(obj) = p.add_payment(gid.clone(), me.clone(), other.clone(), amount, None) {
                            items.push((obj, 'p'));
                        }
                        // Both sides often log the same repayment: the payer on their
                        // phone, the payee on theirs. That is the duplicate the app is
                        // meant to spot, so make it happen regularly.
                        if rng.chance(35) {
                            let j = cast.iter().position(|c| *c == other).unwrap_or(0);
                            if let Ok(obj) = ps[j].add_payment(gid.clone(), me.clone(), other.clone(), amount, None) {
                                items.push((obj, 'p'));
                            }
                        }
                    }
                }
                5 => {
                    // Only items this phone has actually received can be edited, and the
                    // newest few are the ones two phones are likely to race on.
                    let known = p.detail(gid.clone()).unwrap();
                    let es: Vec<String> = known
                        .activity
                        .iter()
                        .filter(|a| !a.voided && a.paid_by.len() + a.owed_by.len() > 0 && matches!(a.kind, dac::ledger::ActivityKind::Expense))
                        .map(|a| a.obj.clone())
                        .collect();
                    if !es.is_empty() {
                        let tail = es.len().min(5);
                        let obj = es[es.len() - 1 - rng.below(tail)].clone();
                        let _ = p.edit_expense(
                            gid.clone(),
                            obj,
                            Some(format!("fixed {step}")),
                            vec![share(&me, amount)],
                            vec![share(&other, amount)],
                        );
                    }
                }
                6 => {
                    let ps_: Vec<&(String, char)> = items.iter().filter(|(_, k)| *k == 'p').collect();
                    if !ps_.is_empty() {
                        let obj = ps_[rng.below(ps_.len())].0.clone();
                        let _ = p.edit_payment(gid.clone(), obj, amount, None);
                    }
                }
                7 => {
                    if !items.is_empty() {
                        let obj = items[rng.below(items.len())].0.clone();
                        let _ = p.delete_item(gid.clone(), obj);
                    }
                }
                8 => {
                    if rng.chance(50) {
                        if let Ok(obj) = p.add_note(gid.clone(), format!("note {step} by {me}")) {
                            items.push((obj, 'n'));
                        }
                    } else {
                        let ns: Vec<&(String, char)> = items.iter().filter(|(_, k)| *k == 'n').collect();
                        if !ns.is_empty() {
                            let obj = ns[rng.below(ns.len())].0.clone();
                            let _ = p.delete_note(gid.clone(), obj);
                        }
                    }
                }
                _ => {
                    // rare structural changes: a ghost, a hand-over, a removal
                    match rng.below(3) {
                        0 => {
                            let g = format!("Ghost{step}");
                            if ps[0].add_ghost(gid.clone(), g.clone()).is_ok() {
                                ghosts.push(g);
                            }
                        }
                        1 => {
                            if !ghosts.is_empty() {
                                let g = ghosts[rng.below(ghosts.len())].clone();
                                let _ = ps[0].assign_ghost(gid.clone(), g, other.clone());
                            }
                        }
                        _ => {
                            if n > 2 && rng.chance(30) {
                                let victim = cast[1 + rng.below(n - 1)].clone();
                                let _ = ps[0].remove_member(gid.clone(), victim);
                            }
                        }
                    }
                }
            }

            // the phone that just acted must still be able to describe its own group
            let d = p.detail(gid.clone()).unwrap();
            assert!(d.members.iter().all(|m| m.net.checked_abs().is_some()), "balance overflowed");
        }

        mesh(&ps, &gid);
        let d = ps[0].detail(gid.clone()).unwrap();
        conflicts += d.summary.conflicts as usize;
        dups += d.activity.iter().filter(|a| a.flagged_duplicate).count();

        // -- updates file: a brand new phone can be brought fully up to date by file alone
        let bytes = ps[0].export_updates(gid.clone()).unwrap();
        let fresh = mem();
        fresh.join_group(ps[0].invite_code(gid.clone()).unwrap(), "Latecomer".into()).unwrap();
        fresh.import_updates(bytes.clone()).unwrap();
        let again = fresh.import_updates(bytes).unwrap();
        assert_eq!(again.received, 0, "seed {seed}: importing the same file twice added entries");
        // the newcomer is not a member yet, but must see the same shared facts
        let before = view(&fresh, &gid);
        let text = ps[0].export_updates_text(gid.clone()).unwrap();
        fresh.import_updates_text(text).unwrap();
        assert_eq!(view(&fresh, &gid), before, "seed {seed}: the text form disagreed with the file form");
    }

    println!("app fuzz: {runs} workloads, {ops} operations, {syncs} syncs, {conflicts} conflicts, {dups} duplicate flags");
}

// ---------------------------------------------------------------- hostile input

/// Anything that can arrive from outside: random bytes, truncated and bit-flipped copies of
/// real messages, and text that merely looks right. None of it may panic, and none of it may
/// change the group.
#[test]
fn hostile_input_never_panics_or_corrupts() {
    let runs = env_num("FUZZ_RUNS", 24) * 40;
    let mut rng = Rng::new(env_num("FUZZ_SEED", 0) ^ 0xf00d);

    let (gid, ps) = party(3);
    let a = &ps[0];
    a.add_expense(gid.clone(), Some("Dinner".into()), vec![share("Asha", 3000)], vec![share("Asha", 1000), share("Bala", 1000), share("Chirag", 1000)]).unwrap();
    mesh(&ps, &gid);
    let good_view = view(a, &gid);

    // real messages to mutate
    let invite = a.invite_code(gid.clone()).unwrap();
    let card = ps[1].member_card(gid.clone()).unwrap();
    let updates = a.export_updates(gid.clone()).unwrap();
    let updates_text = a.export_updates_text(gid.clone()).unwrap();
    let other_group = {
        let x = mem();
        let g = x.create_group("Other".into(), "Zara".into(), "INR".into()).unwrap();
        x.add_expense(g.clone(), Some("Not yours".into()), vec![share("Zara", 500)], vec![share("Zara", 500)]).unwrap();
        x.export_updates(g).unwrap()
    };

    let prefixes: [&str; 9] = ["", "DAC1:", "DACM1:", "DACU1:", "DACX1", "DACX2", "data:text/plain,", "\u{0}", "null"];

    for round in 0..runs {
        // ---- bytes aimed at the updates importer
        let payload: Vec<u8> = match rng.below(6) {
            0 => rng.blob(4096),
            1 => {
                // bit flip inside a real file
                let mut v = updates.clone();
                if !v.is_empty() {
                    let at = rng.below(v.len());
                    v[at] ^= 1 << rng.below(8);
                }
                v
            }
            2 => updates[..rng.below(updates.len() + 1)].to_vec(), // truncated
            3 => {
                let mut v = updates.clone();
                v.extend(rng.blob(256)); // trailing rubbish
                v
            }
            4 => other_group.clone(), // a valid file for a group this phone is not in
            _ => {
                let mut v = updates.clone();
                v.extend_from_slice(&updates); // doubled
                v
            }
        };
        let _ = a.import_updates(payload);

        // ---- text aimed at every text parser
        let text: String = match rng.below(5) {
            0 => String::from_utf8_lossy(&rng.blob(512)).into_owned(),
            1 => {
                let mut s = updates_text.clone();
                let keep = rng.below(s.len() + 1);
                s.truncate(keep);
                s
            }
            2 => format!("{}{}", prefixes[rng.below(prefixes.len())], String::from_utf8_lossy(&rng.blob(200))),
            3 => {
                let mut s = invite.clone();
                if s.len() > 6 {
                    let at = 5 + rng.below(s.len() - 5);
                    s.replace_range(at..at + 1, "A");
                }
                s
            }
            _ => "\u{feff}".repeat(rng.below(50)) + &card,
        };
        let _ = a.import_updates_text(text.clone());
        let _ = a.accept_member_card(text.clone());
        // joining from rubbish must fail cleanly on a throwaway phone
        let scratch = mem();
        let _ = scratch.join_group(text.clone(), "Nobody".into());

        // ---- frames aimed at the sync session
        let responder = a.clone().sync_responder();
        let _ = responder.start();
        for _ in 0..3 {
            let frame = match rng.below(3) {
                0 => rng.blob(600),
                1 => {
                    let mut f = b"DAC1".to_vec();
                    f.extend(rng.blob(200));
                    f
                }
                _ => vec![0u8; rng.below(70_000)], // including over the frame limit
            };
            if responder.on_frame(frame).is_err() {
                break; // a refused frame ends the session, which is correct
            }
        }

        // ---- the group must be untouched by all of it
        if round % 25 == 0 {
            assert_eq!(view(a, &gid), good_view, "hostile input changed the group (round {round})");
        }
    }

    assert_eq!(view(a, &gid), good_view, "hostile input changed the group");
    mesh(&ps, &gid);
    println!("hostile fuzz: {runs} rounds of malformed files, text and sync frames survived");
}

// ---------------------------------------------------------------- money helpers

/// The money helpers take numbers straight from user input and from other people's entries,
/// so they must survive extremes without panicking (no overflow, no lost or invented paise).
#[test]
fn money_helpers_survive_extreme_values() {
    use dac::money::{format_paise, pairwise, parse_paise, settle_suggestions, split_weighted};
    use std::collections::BTreeMap;

    let runs = env_num("FUZZ_RUNS", 24) * 400;
    let mut rng = Rng::new(env_num("FUZZ_SEED", 0) ^ 0xca54);

    let edge = [0i64, 1, -1, 2, 99, 100, i64::MAX, i64::MIN, i64::MAX / 2, 1_000_000_000_000];

    for _ in 0..runs {
        // -- parsing whatever someone can type
        let typed: String = match rng.below(6) {
            0 => String::from_utf8_lossy(&rng.blob(24)).into_owned(),
            1 => format!("{}", rng.next() as i64),
            2 => format!("{}.{}", rng.next() % 1_000_000_000, rng.next() % 1000),
            3 => "9".repeat(1 + rng.below(40)),
            4 => format!("-{}", "8".repeat(1 + rng.below(25))),
            _ => format!("{}{}", ["", "₹", " ", "+", "-", "."][rng.below(6)], rng.next() % 100000),
        };
        if let Some(p) = parse_paise(&typed) {
            // whatever we accept must format and re-parse to the same number
            let shown = format_paise(p);
            assert!(!shown.is_empty(), "formatted an empty string for {p}");
            assert_eq!(parse_paise(&shown), Some(p), "{typed:?} -> {p} -> {shown:?} doesn't read back");
        }
        // every amount the app can hold reads back from how it's shown, grouped or not
        let any = 1 + (rng.next() % 1_000_000_000_000) as i64;
        assert_eq!(parse_paise(&format_paise(any)), Some(any), "{any} shown as {} doesn't read back", format_paise(any));
        assert_eq!(parse_paise(&format_paise(any).replace(',', "")), Some(any));

        // -- splitting a total across people by weight
        let total = if rng.chance(30) { edge[rng.below(edge.len())] } else { (rng.next() % 100_000_000) as i64 };
        let count = 1 + rng.below(12);
        let names: Vec<String> = (0..count).map(|i| format!("p{i}")).collect();
        let weights: Vec<i64> = (0..count)
            .map(|_| if rng.chance(25) { edge[rng.below(edge.len())] } else { (rng.next() % 1000) as i64 })
            .collect();
        if let Some(parts) = split_weighted(total, &names, &weights) {
            let sum: i64 = parts.iter().map(|(_, v)| *v).sum();
            assert_eq!(sum, total, "split lost or invented money: {total} -> {parts:?}");
            // Shares that round down to nothing are left out on purpose (the protocol only
            // carries positive amounts), so the result is a subset, sorted and without
            // repeats, and every share in it is real money.
            assert!(parts.len() <= names.len(), "split invented a person: {parts:?}");
            assert!(parts.iter().all(|(_, v)| *v > 0), "split produced a zero or negative share: {parts:?}");
            assert!(parts.windows(2).all(|w| w[0].0 < w[1].0), "split result is not sorted and unique: {parts:?}");
            assert!(parts.iter().all(|(n, _)| names.contains(n)), "split named someone who was not there");
            // fair: nobody is more than a paisa off their exact proportional share
            let wsum: i128 = weights.iter().map(|w| *w as i128).sum();
            for (i, n) in names.iter().enumerate() {
                let got = parts.iter().find(|(m, _)| m == n).map(|(_, v)| *v).unwrap_or(0) as i128;
                let exact_x = total as i128 * weights[i] as i128; // exact share times wsum
                assert!((got * wsum - exact_x).abs() < wsum, "{n} got {got} of {total} by weights {weights:?}");
            }
        }

        // -- settlement suggestions from arbitrary balances
        let mut net: BTreeMap<String, i64> = BTreeMap::new();
        let people = 2 + rng.below(8);
        let mut running = 0i64;
        for i in 0..people - 1 {
            let v = (rng.next() % 2_000_000) as i64 - 1_000_000;
            running = running.saturating_add(v);
            net.insert(format!("q{i}"), v);
        }
        net.insert(format!("q{}", people - 1), -running); // a real set of balances sums to zero
        let moves = settle_suggestions(&net);
        let mut after = net.clone();
        for (from, to, amount) in &moves {
            assert!(*amount > 0, "a settlement suggested a non-positive amount");
            *after.get_mut(from).unwrap() = after[from].saturating_add(*amount);
            *after.get_mut(to).unwrap() = after[to].saturating_sub(*amount);
        }
        assert!(after.values().all(|v| *v == 0), "settling the suggestions did not clear the balances: {after:?}");
        assert!(moves.len() < people, "more transfers than people minus one: {moves:?}");

        // -- who owes whom, from random expenses and payments: each person's debts and credits
        // net to their balance, one direction per pair
        let folk: Vec<String> = (0..2 + rng.below(6)).map(|i| format!("r{i}")).collect();
        let mut expenses = Vec::new();
        for _ in 0..rng.below(8) {
            let amount = 1 + (rng.next() % 10_000_000) as i64;
            let payers: Vec<String> = folk.iter().filter(|_| rng.chance(40)).cloned().collect();
            let payers = if payers.is_empty() { vec![folk[0].clone()] } else { payers };
            let owers: Vec<String> = folk.iter().filter(|_| rng.chance(60)).cloned().collect();
            let owers = if owers.is_empty() { vec![folk[folk.len() - 1].clone()] } else { owers };
            let paid = split_weighted(amount, &payers, &vec![1; payers.len()]).unwrap();
            let w: Vec<i64> = owers.iter().map(|_| 1 + (rng.next() % 5) as i64).collect();
            let owed = split_weighted(amount, &owers, &w).unwrap();
            expenses.push((paid, owed));
        }
        let mut pays = Vec::new();
        for _ in 0..rng.below(4) {
            let a = rng.below(folk.len());
            let b = (a + 1 + rng.below(folk.len() - 1)) % folk.len();
            pays.push((folk[a].clone(), folk[b].clone(), 1 + (rng.next() % 1_000_000) as i64));
        }
        let pw = pairwise(&expenses, &pays);
        for who in &folk {
            let mut bal = 0i64;
            for (paid, owed) in &expenses {
                bal += paid.iter().filter(|(n, _)| n == who).map(|(_, v)| v).sum::<i64>();
                bal -= owed.iter().filter(|(n, _)| n == who).map(|(_, v)| v).sum::<i64>();
            }
            for (f, t, a) in &pays {
                if f == who { bal += a; }
                if t == who { bal -= a; }
            }
            let owed_to: i64 = pw.iter().filter(|((_, c), _)| c == who).map(|(_, a)| a).sum();
            let owes: i64 = pw.iter().filter(|((d, _), _)| d == who).map(|(_, a)| a).sum();
            assert_eq!(owed_to - owes, bal, "{who}: pairwise debts don't net to the balance");
        }
        assert!(pw.values().all(|a| *a > 0) && pw.keys().all(|(a, b)| a != b && !pw.contains_key(&(b.clone(), a.clone()))));
    }
    println!("money fuzz: {runs} rounds of extreme amounts, splits and settlements held");
}

// ---------------------------------------------------------------- persistence

/// Everything a phone knows must survive being closed and reopened. The database is the
/// only thing that carries a group between launches, so a random history is written, the
/// ledger is dropped, and the reopened one must describe exactly the same group.
#[test]
fn groups_survive_closing_and_reopening_the_database() {
    let runs = env_num("FUZZ_RUNS", 24) / 2 + 1;
    let steps = env_num("FUZZ_STEPS", 150);
    let seed0 = env_num("FUZZ_SEED", 0);

    for run in 0..runs {
        let seed = seed0 + run;
        let mut rng = Rng::new(seed ^ 0xd15c);
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("dac.db").to_string_lossy().into_owned();

        // a second phone, kept in memory, so the saved one also receives entries over sync
        let friend = mem();

        let (gid, before, groups_before) = {
            let me = Ledger::open(path.clone()).unwrap();
            let gid = me.create_group("Saved".into(), "Asha".into(), "INR".into()).unwrap();
            friend.join_group(me.invite_code(gid.clone()).unwrap(), "Bala".into()).unwrap();
            me.accept_member_card(friend.member_card(gid.clone()).unwrap()).unwrap();
            sync(&me, &friend, &gid);

            for step in 0..steps {
                let amount = *[10_000i64, 25_000, 50_000].get(rng.below(3)).unwrap();
                match rng.below(6) {
                    0..=2 => {
                        let _ = me.add_expense(
                            gid.clone(),
                            Some(format!("bill {step}")),
                            vec![share("Asha", amount)],
                            vec![share("Asha", amount / 2), share("Bala", amount - amount / 2)],
                        );
                    }
                    3 => {
                        let _ = me.add_payment(gid.clone(), "Bala".into(), "Asha".into(), amount, None);
                    }
                    4 => {
                        let _ = friend.add_expense(
                            gid.clone(),
                            Some(format!("their bill {step}")),
                            vec![share("Bala", amount)],
                            vec![share("Asha", amount)],
                        );
                        sync(&friend, &me, &gid);
                    }
                    _ => {
                        let _ = me.add_note(gid.clone(), format!("note {step}"));
                    }
                }
                if rng.chance(10) {
                    let _ = me.set_archived(gid.clone(), rng.chance(50));
                    let _ = me.rename_group(gid.clone(), format!("Saved {step}"));
                }
            }
            let view_before = view(&me, &gid);
            let groups_before = me.groups().unwrap().len();
            (gid, view_before, groups_before)
            // `me` is dropped here: the database file is all that is left
        };

        let reopened = Ledger::open(path.clone()).unwrap();
        assert_eq!(view(&reopened, &gid), before, "seed {seed}: the group changed across a restart");
        assert_eq!(reopened.groups().unwrap().len(), groups_before, "seed {seed}: groups went missing across a restart");

        // and it must still be a working member: able to sync and to add to the history
        reopened
            .add_expense(gid.clone(), Some("after restart".into()), vec![share("Asha", 1000)], vec![share("Bala", 1000)])
            .unwrap();
        sync(&reopened, &friend, &gid);
        sync(&friend, &reopened, &gid);
        assert_eq!(view(&reopened, &gid), view(&friend, &gid), "seed {seed}: a reopened phone no longer agrees with its group");
    }
    println!("persistence fuzz: {runs} databases closed, reopened and still correct");
}

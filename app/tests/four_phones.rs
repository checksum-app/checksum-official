//! Four phones, each its own Ledger (own database, own keys), talking only through real
//! encrypted SyncSessions or the updates text/file. Every scenario ends by checking that all
//! four show exactly the same group: balances, items, conflicts, duplicate flags and notes.

use dac::ledger::{Activity, GroupDetail, Share};
use dac::{Ledger, SyncSession};
use std::sync::Arc;

fn share(name: &str, amount: i64) -> Share {
    Share { name: name.into(), amount }
}

fn sync(initiator: &Arc<Ledger>, responder: &Arc<Ledger>, gid: &str) -> (Arc<SyncSession>, Arc<SyncSession>) {
    let a = initiator.clone().sync_initiator(gid.into()).unwrap();
    let b = responder.clone().sync_responder();
    let mut to_b = a.start().unwrap();
    let mut to_a = b.start().unwrap();
    for _ in 0..10_000 {
        for f in std::mem::take(&mut to_b) {
            assert!(f.len() <= 65535);
            to_a.extend(b.on_frame(f).unwrap());
        }
        for f in std::mem::take(&mut to_a) {
            to_b.extend(a.on_frame(f).unwrap());
        }
        if a.is_done() && b.is_done() && to_a.is_empty() && to_b.is_empty() {
            return (a, b);
        }
    }
    panic!("sync did not finish");
}

/// Everything about the group that must be the same on every phone (nothing phone-specific
/// like "my" balance or who's looking).
fn view(l: &Ledger, gid: &str) -> String {
    let d: GroupDetail = l.detail(gid.into()).unwrap();
    let mut members: Vec<String> = d.members.iter().map(|m| format!("{}={}{}{}", m.name, m.net, if m.removed { " removed" } else { "" }, if m.ghost { " ghost" } else { "" })).collect();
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
    format!("members {members:?}\nitems {items:#?}\nnotes {notes:?}\nghosts {ghosts:?}\nconflicts {}", d.summary.conflicts)
}

/// Every phone syncs with every other until nothing changes, then all must agree.
fn mesh(ps: &[&Arc<Ledger>], gid: &str) {
    for _ in 0..3 {
        for i in 0..ps.len() {
            for j in 0..ps.len() {
                if i != j {
                    sync(ps[i], ps[j], gid);
                }
            }
        }
    }
    let v0 = view(ps[0], gid);
    for p in &ps[1..] {
        assert_eq!(view(p, gid), v0, "phones disagree");
    }
    let d = ps[0].detail(gid.into()).unwrap();
    assert_eq!(d.members.iter().map(|m| m.net).sum::<i64>(), 0, "balances must sum to zero");
    for p in ps {
        assert_eq!(p.detail(gid.into()).unwrap().waiting, 0, "nothing left waiting");
    }
}

fn mem() -> Arc<Ledger> {
    Ledger::open(":memory:".into()).unwrap()
}

/// Asha makes the group; Bala, Chirag and Dev join (Asha scans their member cards).
fn four() -> (String, [Arc<Ledger>; 4]) {
    let ps = [mem(), mem(), mem(), mem()];
    let gid = ps[0].create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    for (p, n) in ps[1..].iter().zip(["Bala", "Chirag", "Dev"]) {
        p.join_group(ps[0].invite_code(gid.clone()).unwrap(), n.into()).unwrap();
        ps[0].accept_member_card(p.member_card(gid.clone()).unwrap()).unwrap();
    }
    let r: Vec<&Arc<Ledger>> = ps.iter().collect();
    mesh(&r, &gid);
    (gid, ps)
}

fn all(ps: &[Arc<Ledger>; 4]) -> Vec<&Arc<Ledger>> {
    ps.iter().collect()
}

#[test]
fn gossip_reaches_everyone_through_a_chain_of_phones() {
    let (gid, ps) = four();
    let [a, b, c, d] = &ps;
    a.add_expense(gid.clone(), Some("Hotel".into()), vec![share("Asha", 4000)], vec![share("Asha", 1000), share("Bala", 1000), share("Chirag", 1000), share("Dev", 1000)]).unwrap();
    d.add_expense(gid.clone(), Some("Fuel".into()), vec![share("Dev", 900)], vec![share("Asha", 300), share("Chirag", 300), share("Dev", 300)]).unwrap();
    // A only ever meets B, B meets C, C meets D: news travels phone to phone
    sync(a, b, &gid);
    sync(b, c, &gid);
    sync(c, d, &gid);
    sync(d, c, &gid);
    sync(c, b, &gid);
    sync(b, a, &gid);
    for p in [a, b, c] {
        assert_eq!(view(p, &gid), view(d, &gid), "a chain is enough to converge");
    }
    assert_eq!(a.detail(gid.clone()).unwrap().me.net, 3000 - 300);
    mesh(&all(&ps), &gid);
}

#[test]
fn three_people_edit_one_item_offline_and_one_edit_resolves_it_everywhere() {
    let (gid, ps) = four();
    let [a, b, c, d] = &ps;
    let obj = a.add_expense(gid.clone(), Some("Dinner".into()), vec![share("Asha", 4000)], vec![share("Asha", 1000), share("Bala", 1000), share("Chirag", 1000), share("Dev", 1000)]).unwrap();
    mesh(&all(&ps), &gid);
    // all offline, three different corrections of the same bill
    b.edit_expense(gid.clone(), obj.clone(), Some("Dinner".into()), vec![share("Asha", 4400)], vec![share("Asha", 1100), share("Bala", 1100), share("Chirag", 1100), share("Dev", 1100)]).unwrap();
    c.edit_expense(gid.clone(), obj.clone(), Some("Dinner + tip".into()), vec![share("Asha", 4000)], vec![share("Asha", 1000), share("Bala", 1000), share("Chirag", 1000), share("Dev", 1000)]).unwrap();
    d.edit_expense(gid.clone(), obj.clone(), Some("Dinner".into()), vec![share("Asha", 3600)], vec![share("Asha", 900), share("Bala", 900), share("Chirag", 900), share("Dev", 900)]).unwrap();
    mesh(&all(&ps), &gid);
    let det = a.detail(gid.clone()).unwrap();
    assert_eq!(det.summary.conflicts, 1, "a conflict, not a silent winner");
    assert!(det.members.iter().all(|m| m.net == 0), "and it's left out of everyone's balance until fixed");
    // anyone involved picks the right version; that single edit settles it everywhere
    a.edit_expense(gid.clone(), obj, Some("Dinner".into()), vec![share("Asha", 4400)], vec![share("Asha", 1100), share("Bala", 1100), share("Chirag", 1100), share("Dev", 1100)]).unwrap();
    mesh(&all(&ps), &gid);
    let det = d.detail(gid.clone()).unwrap();
    assert_eq!(det.summary.conflicts, 0);
    assert_eq!(det.me.net, -1100);
}

#[test]
fn removal_while_the_removed_phone_is_offline() {
    let (gid, ps) = four();
    let [a, b, c, d] = &ps;
    d.add_expense(gid.clone(), Some("Snacks".into()), vec![share("Dev", 600)], vec![share("Bala", 300), share("Dev", 300)]).unwrap();
    mesh(&all(&ps), &gid);
    a.remove_member(gid.clone(), "Dev".into()).unwrap();
    // Dev hasn't heard yet and adds something: it stands, identically everywhere (known limit)
    d.add_expense(gid.clone(), Some("Late".into()), vec![share("Dev", 200)], vec![share("Chirag", 200)]).unwrap();
    mesh(&all(&ps), &gid);
    let dd = d.detail(gid.clone()).unwrap();
    assert!(dd.summary.removed && !dd.summary.is_member, "Dev's phone knows it was removed");
    assert!(d.add_expense(gid.clone(), None, vec![share("Dev", 10)], vec![share("Bala", 10)]).is_err(), "and can't add more");
    assert!(b.add_expense(gid.clone(), None, vec![share("Bala", 10)], vec![share("Dev", 10)]).is_err(), "nobody can charge Dev anew");
    // what's owed to Dev can still be paid back, by either side of it
    b.add_payment(gid.clone(), "Bala".into(), "Dev".into(), 300, None).unwrap();
    c.add_payment(gid.clone(), "Chirag".into(), "Dev".into(), 200, None).unwrap();
    mesh(&all(&ps), &gid);
    assert_eq!(a.detail(gid.clone()).unwrap().members.iter().find(|m| m.name == "Dev").unwrap().net, 0);
}

#[test]
fn a_ghost_joins_as_themself_while_others_are_offline_and_another_ghost_is_handed_over() {
    let ps = [mem(), mem(), mem(), mem()];
    let [a, b, c, d] = &ps;
    let gid = a.create_group("Flat".into(), "Asha".into(), "INR".into()).unwrap();
    for (p, n) in [(b, "Bala"), (c, "Chirag")] {
        p.join_group(a.invite_code(gid.clone()).unwrap(), n.into()).unwrap();
        a.accept_member_card(p.member_card(gid.clone()).unwrap()).unwrap();
    }
    a.add_ghost(gid.clone(), "Dev".into()).unwrap();
    a.add_ghost(gid.clone(), "Zed".into()).unwrap();
    let three: Vec<&Arc<Ledger>> = vec![a, b, c];
    mesh(&three, &gid);
    let rent = b.add_expense(gid.clone(), Some("Rent".into()), vec![share("Dev", 900)], vec![share("Bala", 450), share("Dev", 450)]).unwrap();
    mesh(&three, &gid);

    // Dev installs the app and joins as "Dev": the request rides on his first sync with Asha
    d.join_group(b.invite_code(gid.clone()).unwrap(), "Dev".into()).unwrap();
    sync(d, a, &gid);
    let jr = a.detail(gid.clone()).unwrap().join_requests;
    assert!(jr.len() == 1 && jr[0].is_ghost);
    a.approve_join(gid.clone(), jr[0].key.clone()).unwrap();
    // meanwhile Chirag, offline, still charges "Dev" and "Zed"; Asha hands Zed to Chirag
    c.add_expense(gid.clone(), Some("Cab".into()), vec![share("Chirag", 300)], vec![share("Dev", 150), share("Zed", 150)]).unwrap();
    a.assign_ghost(gid.clone(), "Zed".into(), "Chirag".into()).unwrap();
    mesh(&all(&ps), &gid);

    let dd = d.detail(gid.clone()).unwrap();
    assert!(dd.summary.is_member, "Dev is in, as Dev");
    assert_eq!(dd.me.net, 450 - 150, "with the ghost's balance as his own");
    assert!(dd.members.iter().all(|m| !m.ghost && m.name != "Zed"), "Zed folded into Chirag; nobody is a ghost now");
    let cab = dd.activity.iter().find(|x| x.note.as_deref() == Some("Cab")).unwrap();
    assert_eq!(cab.handed, vec!["Zed".to_string()], "the Cab says Zed's part is Chirag's");
    // Dev now speaks for what was kept for him; the name Zed is closed
    d.edit_expense(gid.clone(), rent, Some("Rent".into()), vec![share("Dev", 1000)], vec![share("Bala", 500), share("Dev", 500)]).unwrap();
    assert!(b.add_expense(gid.clone(), None, vec![share("Bala", 10)], vec![share("Zed", 10)]).is_err());
    mesh(&all(&ps), &gid);
    assert_eq!(c.detail(gid.clone()).unwrap().me.net, 300 - 150, "Chirag paid the cab and now carries Zed's half");
}

#[test]
fn the_same_payment_recorded_on_two_phones_is_flagged_everywhere_not_lost() {
    let (gid, ps) = four();
    let [a, b, _, _] = &ps;
    a.add_expense(gid.clone(), None, vec![share("Asha", 1000)], vec![share("Bala", 1000)]).unwrap();
    mesh(&all(&ps), &gid);
    a.add_payment(gid.clone(), "Bala".into(), "Asha".into(), 1000, Some("cash".into())).unwrap();
    b.add_payment(gid.clone(), "Bala".into(), "Asha".into(), 1000, Some("UPI".into())).unwrap();
    mesh(&all(&ps), &gid);
    for p in &ps {
        let d = p.detail(gid.clone()).unwrap();
        assert_eq!(d.duplicates.len(), 1, "both phones flag the pair");
        assert_eq!(d.activity.iter().filter(|x| x.flagged_duplicate).count(), 2);
    }
    // both still count until someone deletes one; then Bala's back to even
    let dup = b.detail(gid.clone()).unwrap().activity.into_iter().find(|x| x.flagged_duplicate && x.note.as_deref() == Some("UPI")).unwrap();
    b.delete_item(gid.clone(), dup.obj).unwrap();
    mesh(&all(&ps), &gid);
    assert_eq!(a.detail(gid.clone()).unwrap().me.net, 0);
}

#[test]
fn a_phone_with_no_network_keeps_up_through_text_and_files_only() {
    let (gid, ps) = four();
    let [a, b, c, d] = &ps;
    a.add_expense(gid.clone(), Some("Tickets".into()), vec![share("Asha", 800)], vec![share("Asha", 200), share("Bala", 200), share("Chirag", 200), share("Dev", 200)]).unwrap();
    b.add_payment(gid.clone(), "Bala".into(), "Asha".into(), 200, None).unwrap();
    sync(a, b, &gid);
    sync(b, c, &gid);
    // Dev never syncs; a WhatsApp'd code from Asha, twice (the second changes nothing), then a file from Bala
    let t = a.export_updates_text(gid.clone()).unwrap();
    assert!(d.import_updates_text(t.clone()).unwrap().received > 0);
    assert_eq!(d.import_updates_text(t).unwrap().received, 0, "importing the same code again is harmless");
    d.import_updates(b.export_updates(gid.clone()).unwrap()).unwrap();
    assert_eq!(view(d, &gid), view(b, &gid));
    // and Dev's own expense goes back the same way
    d.add_expense(gid.clone(), Some("Water".into()), vec![share("Dev", 120)], vec![share("Asha", 60), share("Dev", 60)]).unwrap();
    c.import_updates_text(d.export_updates_text(gid.clone()).unwrap()).unwrap();
    mesh(&all(&ps), &gid);
}

#[test]
fn deleting_a_group_and_rejoining_brings_you_back_as_yourself() {
    let (gid, ps) = four();
    let [a, b, c, _] = &ps;
    a.add_expense(gid.clone(), None, vec![share("Chirag", 900)], vec![share("Asha", 300), share("Bala", 300), share("Chirag", 300)]).unwrap();
    mesh(&all(&ps), &gid);
    let before = c.detail(gid.clone()).unwrap().me.net;
    c.leave_group(gid.clone()).unwrap();
    assert!(c.groups().unwrap().is_empty());
    // any member's invite; whatever name is typed, Chirag comes back as Chirag
    c.join_group(b.invite_code(gid.clone()).unwrap(), "someone else".into()).unwrap();
    sync(c, b, &gid);
    let d = c.detail(gid.clone()).unwrap();
    assert!(d.summary.is_member, "recognised straight away, no approval needed");
    assert_eq!((d.summary.my_name.as_str(), d.me.net), ("Chirag", before));
    c.add_expense(gid.clone(), None, vec![share("Chirag", 100)], vec![share("Asha", 100)]).unwrap();
    mesh(&all(&ps), &gid);
}

#[test]
fn notes_and_archive_are_local_or_shared_as_they_should_be() {
    let (gid, ps) = four();
    let [a, b, c, d] = &ps;
    let n = b.add_note(gid.clone(), "Keys under the mat".into()).unwrap();
    c.add_note(gid.clone(), "Checkout at 11".into()).unwrap();
    d.set_archived(gid.clone(), true).unwrap();
    mesh(&all(&ps), &gid);
    assert_eq!(a.detail(gid.clone()).unwrap().notes.len(), 2);
    assert!(a.delete_note(gid.clone(), n.clone()).is_err(), "only the author takes a note down");
    b.delete_note(gid.clone(), n).unwrap();
    mesh(&all(&ps), &gid);
    assert_eq!(d.detail(gid.clone()).unwrap().notes.len(), 1);
    assert!(d.groups().unwrap()[0].archived && !a.groups().unwrap()[0].archived, "archiving is this phone's choice only");
}

/// Small deterministic PRNG so the run is the same every time.
struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn pick(&mut self, n: usize) -> usize {
        (self.next() % n as u64) as usize
    }
}

#[test]
fn four_phones_random_offline_edits_and_random_syncs_always_converge() {
    let names = ["Asha", "Bala", "Chirag", "Dev"];
    for seed in 1..=6u64 {
        let (gid, ps) = four();
        let mut rng = Rng(0x9E3779B97F4A7C15 ^ seed);
        let mut objs: Vec<String> = vec![];
        let mut pays: Vec<String> = vec![];
        for _ in 0..160 {
            let i = rng.pick(4);
            let p = &ps[i];
            let me = names[i];
            match rng.pick(10) {
                0..=2 => {
                    // an expense I paid, split with a random set of people
                    let mut who: Vec<&str> = names.iter().copied().filter(|_| rng.pick(2) == 0).collect();
                    if who.is_empty() {
                        who.push(me);
                    }
                    let total = 100 * (1 + rng.pick(50) as i64);
                    let owed = dac::ledger::split_amount(total, who.iter().map(|s| s.to_string()).collect(), who.iter().map(|_| 1).collect()).unwrap();
                    if let Ok(o) = p.add_expense(gid.clone(), None, vec![share(me, total)], owed) {
                        objs.push(o);
                    }
                }
                3 if !objs.is_empty() => {
                    let o = objs[rng.pick(objs.len())].clone();
                    let total = 100 * (1 + rng.pick(50) as i64);
                    let _ = p.edit_expense(gid.clone(), o, None, vec![share(me, total)], vec![share(names[rng.pick(4)], total)]);
                }
                4 if !objs.is_empty() => {
                    let _ = p.delete_item(gid.clone(), objs[rng.pick(objs.len())].clone());
                }
                5 => {
                    let to = names[(i + 1 + rng.pick(3)) % 4];
                    if let Ok(o) = p.add_payment(gid.clone(), me.into(), to.into(), 100 * (1 + rng.pick(10) as i64), None) {
                        pays.push(o);
                    }
                }
                6 if !pays.is_empty() => {
                    let _ = p.edit_payment(gid.clone(), pays[rng.pick(pays.len())].clone(), 100 * (1 + rng.pick(10) as i64), None);
                }
                7 => {
                    let _ = p.add_note(gid.clone(), format!("note {}", rng.next() % 1000));
                }
                _ => {
                    let j = (i + 1 + rng.pick(3)) % 4;
                    sync(p, &ps[j], &gid);
                }
            }
        }
        mesh(&all(&ps), &gid);
    }
}

/// Not a pass/fail test: how the app scales. `cargo test --release -p dac-app --test
/// four_phones capacity -- --ignored --nocapture`
#[test]
#[ignore]
fn capacity_probe() {
    use std::time::Instant;
    for (n, e) in [(10usize, 1000usize), (50, 1000), (50, 5000), (100, 2000), (200, 2000)] {
        let a = mem();
        let gid = a.create_group("Big".into(), "m0".into(), "INR".into()).unwrap();
        let mut phones = vec![];
        for i in 1..n {
            let p = mem();
            p.join_group(a.invite_code(gid.clone()).unwrap(), format!("m{i}")).unwrap();
            a.accept_member_card(p.member_card(gid.clone()).unwrap()).unwrap();
            phones.push(p);
        }
        let mut rng = Rng(42);
        let t = Instant::now();
        for _ in 0..e {
            let k = 2 + rng.pick(5);
            let mut who: Vec<String> = (0..k).map(|_| format!("m{}", rng.pick(n))).collect();
            who.sort();
            who.dedup();
            let total = 100 * (1 + rng.pick(100) as i64);
            let owed = dac::ledger::split_amount(total, who.clone(), who.iter().map(|_| 1).collect()).unwrap();
            a.add_expense(gid.clone(), None, vec![share("m0", total)], owed).unwrap();
        }
        let add = t.elapsed().as_secs_f64() * 1000.0 / e as f64;
        let t = Instant::now();
        let d = a.detail(gid.clone()).unwrap();
        let detail = t.elapsed().as_millis();
        let t = Instant::now();
        let (s, _) = sync(&phones[0], &a, &gid);
        let first_sync = t.elapsed().as_millis();
        let bytes = a.export_updates(gid.clone()).unwrap().len();
        println!(
            "members {n:>3} expenses {e:>5}: add {add:.2} ms/item, open group {detail} ms, first full sync {first_sync} ms, updates file {} KB, members listed {}",
            bytes / 1024,
            d.members.len()
        );
        drop(s);
    }
}

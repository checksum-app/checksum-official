//! End-to-end scenarios checked against known-correct behavior from
//! ledger_sim.py's own test suite: balances, objection lock, AI agent caps.

use ed25519_dalek::SigningKey;
use ledger_core::replica::{day_number, ReceiveResult, Replica, DAY_MS};
use ledger_core::{device_key_for_name, h};
use serde_json::json;
use std::collections::BTreeMap;

fn pk(sk: &SigningKey) -> String {
    hex::encode(sk.verifying_key().to_bytes())
}

fn group_id(creator_pk: &str) -> String {
    h(&vec!["group".to_string(), creator_pk.to_string(), "nonce-1".to_string()]).unwrap()
}

fn data(pairs: &[(&str, serde_json::Value)]) -> BTreeMap<String, serde_json::Value> {
    pairs.iter().map(|(k, v)| (k.to_string(), v.clone())).collect()
}

fn expense(paid_by: &[(&str, i64)], owed_by: &[(&str, i64)]) -> BTreeMap<String, serde_json::Value> {
    let to_json = |side: &[(&str, i64)]| json!(side.iter().map(|(p, v)| json!([p, v])).collect::<Vec<_>>());
    data(&[("paid_by", to_json(paid_by)), ("owed_by", to_json(owed_by))])
}

fn pay(from: &str, to: &str, amount: i64) -> BTreeMap<String, serde_json::Value> {
    data(&[("from", json!(from)), ("to", json!(to)), ("amount", json!(amount))])
}

#[test]
fn balances_settle_to_zero_after_payment() {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let (asha_pk, bala_pk) = (pk(&asha), pk(&bala));
    let gid = group_id(&asha_pk);

    let mut r = Replica::new(asha_pk.clone(), "asha", gid);

    let add_bala = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0);
    assert_eq!(r.receive(add_bala), ReceiveResult::Stored);

    // asha fronts 1500 for dinner, split evenly: asha net +750, bala net -750.
    let dinner = r.make(&asha, &asha_pk, "EXPENSE", "dinner", expense(&[("asha", 150000)], &[("asha", 75000), ("bala", 75000)]), 0);
    assert_eq!(r.receive(dinner), ReceiveResult::Stored);

    let st = r.state();
    assert_eq!(st.net.get("asha"), Some(&75000));
    assert_eq!(st.net.get("bala"), Some(&-75000));
    assert!(st.conflicts.is_empty());
    assert!(st.duplicates.is_empty());

    // bala settles up.
    let settle = r.make(&bala, &bala_pk, "PAY", "settle-1", pay("bala", "asha", 75000), 0);
    assert_eq!(r.receive(settle), ReceiveResult::Stored);

    let st = r.state();
    assert_eq!(st.net.get("asha"), Some(&0));
    assert_eq!(st.net.get("bala"), Some(&0));
}

#[test]
fn objection_lock_blocks_recharge_after_void() {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let (asha_pk, bala_pk) = (pk(&asha), pk(&bala));
    let gid = group_id(&asha_pk);

    let mut r = Replica::new(asha_pk.clone(), "asha", gid);
    let add_bala = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0);
    r.receive(add_bala);

    // asha charges bala for something bala never agreed to.
    let fake = r.make(&asha, &asha_pk, "EXPENSE", "fake", expense(&[("asha", 100000)], &[("bala", 100000)]), 0);
    assert_eq!(r.receive(fake.clone()), ReceiveResult::Stored);

    // bala objects.
    let void = r.make(&bala, &bala_pk, "VOID", "fake", BTreeMap::new(), 0);
    assert_eq!(r.receive(void), ReceiveResult::Stored);

    // asha tries to re-charge bala right back via CORRECT — must be rejected:
    // only bala (the voider) may name bala again on this object.
    let recharge = r.make(&asha, &asha_pk, "CORRECT", "fake", expense(&[("asha", 50000)], &[("bala", 50000)]), 0);
    assert_eq!(r.receive(recharge), ReceiveResult::Rejected);

    // bala correcting themselves (naming only bala) is fine.
    let self_correct = r.make(&bala, &bala_pk, "CORRECT", "fake", expense(&[("bala", 1)], &[("bala", 1)]), 0);
    assert_eq!(r.receive(self_correct), ReceiveResult::Stored);
}

#[test]
fn duplicate_payments_are_flagged_not_lost() {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let (asha_pk, bala_pk) = (pk(&asha), pk(&bala));
    let gid = group_id(&asha_pk);

    let add_bala = {
        let seed = Replica::new(asha_pk.clone(), "asha", gid.clone());
        seed.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0)
    };

    // Two independent devices, each only aware of add_bala, each record the
    // same settlement without having seen the other's entry yet — genuine
    // concurrency (e.g. bala's phone double-taps "settle up" while offline,
    // or two devices settle the same debt before syncing).
    let mut r1 = Replica::new(asha_pk.clone(), "asha", gid.clone());
    assert_eq!(r1.receive(add_bala.clone()), ReceiveResult::Stored);
    let p1 = r1.make(&bala, &bala_pk, "PAY", "settle-1", pay("bala", "asha", 50000), 0);
    assert_eq!(r1.receive(p1.clone()), ReceiveResult::Stored);

    let mut r2 = Replica::new(asha_pk.clone(), "asha", gid.clone());
    assert_eq!(r2.receive(add_bala.clone()), ReceiveResult::Stored);
    let p2 = r2.make(&bala, &bala_pk, "PAY", "settle-2", pay("bala", "asha", 50000), 0);
    assert_eq!(r2.receive(p2.clone()), ReceiveResult::Stored);

    // Merge onto a third replica, as if both devices then synced to a peer.
    let mut merged = Replica::new(asha_pk.clone(), "asha", gid);
    assert_eq!(merged.receive(add_bala), ReceiveResult::Stored);
    assert_eq!(merged.receive(p1), ReceiveResult::Stored);
    assert_eq!(merged.receive(p2), ReceiveResult::Stored);

    let st = merged.state();
    assert_eq!(st.duplicates.len(), 1);
    assert_eq!(st.duplicates[0], ["settle-1".to_string(), "settle-2".to_string()]);
    // Both still count toward the balance — duplicates are flagged, not dropped.
    assert_eq!(st.net.get("bala"), Some(&100000));
    assert_eq!(st.net.get("asha"), Some(&-100000));
}

#[test]
fn correct_pay_follows_the_payment_pair_not_the_expense_rule() {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let chirag = device_key_for_name("chirag");
    let (asha_pk, bala_pk, chirag_pk) = (pk(&asha), pk(&bala), pk(&chirag));
    let gid = group_id(&asha_pk);

    let mut r = Replica::new(asha_pk.clone(), "asha", gid);
    r.receive(r.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0));
    r.receive(r.make(&asha, &asha_pk, "ADD_MEMBER", "m-chirag", data(&[("member", json!("chirag")), ("key", json!(chirag_pk))]), 0));

    let p = r.make(&bala, &bala_pk, "PAY", "p1", pay("bala", "asha", 20000), 0);
    assert_eq!(r.receive(p), ReceiveResult::Stored);

    // bala meant to pay 25000, not 20000 — CORRECT_PAY from either side of
    // the pair is allowed, as long as the (from, to) pair stays the same.
    let fix = r.make(&asha, &asha_pk, "CORRECT_PAY", "p1", pay("bala", "asha", 25000), 0);
    assert_eq!(r.receive(fix), ReceiveResult::Stored);
    assert_eq!(r.state().net.get("asha"), Some(&-25000));

    // chirag is not part of this payment and can't touch it at all.
    let meddle = r.make(&chirag, &chirag_pk, "CORRECT_PAY", "p1", pay("bala", "asha", 1), 0);
    assert_eq!(r.receive(meddle), ReceiveResult::Rejected);

    // Nor can a CORRECT_PAY change who the payment was between.
    let retarget = r.make(&asha, &asha_pk, "CORRECT_PAY", "p1", pay("bala", "chirag", 25000), 0);
    assert_eq!(r.receive(retarget), ReceiveResult::Rejected);
}

#[test]
fn ai_agent_key_is_bounded_by_cap_and_scope() {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let bala_ai = device_key_for_name("bala_ai");
    let (asha_pk, bala_pk, ai_pk) = (pk(&asha), pk(&bala), pk(&bala_ai));
    let gid = group_id(&asha_pk);

    let mut r = Replica::new(asha_pk.clone(), "asha", gid);
    r.receive(r.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0));
    let add_agent = r.make(&bala, &bala_pk, "ADD_AGENT", "ai-bala", data(&[("member", json!("bala")), ("key", json!(ai_pk)), ("cap", json!(5000))]), 0);
    assert_eq!(r.receive(add_agent), ReceiveResult::Stored);

    // Over the cap: rejected even though bala is the payer.
    let over_cap = r.make(&bala_ai, &ai_pk, "EXPENSE", "rent", expense(&[("bala", 9000)], &[("asha", 9000)]), 0);
    assert_eq!(r.receive(over_cap), ReceiveResult::Rejected);

    // Not the owner's expense: rejected even though it's within the cap.
    let not_owner = r.make(&bala_ai, &ai_pk, "EXPENSE", "someone-elses", expense(&[("asha", 4000)], &[("bala", 4000)]), 0);
    assert_eq!(r.receive(not_owner), ReceiveResult::Rejected);

    // In scope and under cap: stored, attributed to the agent key.
    let groceries = r.make(&bala_ai, &ai_pk, "EXPENSE", "groceries", expense(&[("bala", 4000)], &[("asha", 4000)]), 0);
    assert_eq!(r.receive(groceries), ReceiveResult::Stored);
    assert_eq!(r.state().net.get("bala"), Some(&4000));

    // The agent key can never correct, void, or add a device — fully bounded
    // even under a "the model was completely fooled" threat model.
    let void = r.make(&bala_ai, &ai_pk, "VOID", "groceries", BTreeMap::new(), 0);
    assert_eq!(r.receive(void), ReceiveResult::Rejected);
    let add_device = r.make(&bala_ai, &ai_pk, "ADD_DEVICE", "sneaky", data(&[("member", json!("bala")), ("key", json!("ab".repeat(32)))]), 0);
    assert_eq!(r.receive(add_device), ReceiveResult::Rejected);

    // bala can still void the agent's fake charge themselves; balance reverts.
    let real_void = r.make(&bala, &bala_pk, "VOID", "groceries", BTreeMap::new(), 0);
    assert_eq!(r.receive(real_void), ReceiveResult::Stored);
    assert_eq!(r.state().net.get("bala"), Some(&0));
}

/// Setup shared by the shape tests below: asha's group with bala added.
fn asha_and_bala() -> (Replica, SigningKey, String, SigningKey, String) {
    let asha = device_key_for_name("asha");
    let bala = device_key_for_name("bala");
    let (asha_pk, bala_pk) = (pk(&asha), pk(&bala));
    let mut r = Replica::new(asha_pk.clone(), "asha", group_id(&asha_pk));
    let add = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-bala", data(&[("member", json!("bala")), ("key", json!(bala_pk))]), 0);
    assert_eq!(r.receive(add), ReceiveResult::Stored);
    (r, asha, asha_pk, bala, bala_pk)
}

#[test]
fn split_sides_must_already_be_in_sorted_name_order() {
    // Simulator 9c: [[bala], [asha]] has unique names but is not sorted -> rejected, because
    // the same split must have exactly one encoding (and so one id).
    let (mut r, asha, asha_pk, _, _) = asha_and_bala();
    let unsorted = r.make(&asha, &asha_pk, "EXPENSE", "x", expense(&[("asha", 5)], &[("bala", 2), ("asha", 3)]), 0);
    assert_eq!(r.receive(unsorted), ReceiveResult::Rejected);
    let repeated = r.make(&asha, &asha_pk, "EXPENSE", "y", expense(&[("asha", 5)], &[("asha", 2), ("asha", 3)]), 0);
    assert_eq!(r.receive(repeated), ReceiveResult::Rejected);
    let sorted = r.make(&asha, &asha_pk, "EXPENSE", "z", expense(&[("asha", 5)], &[("asha", 3), ("bala", 2)]), 0);
    assert_eq!(r.receive(sorted), ReceiveResult::Stored);
}

#[test]
fn hex_must_be_lowercase() {
    // Simulator 9d: the same key spelled in uppercase is a different string; accepting it
    // would let one device key appear under two spellings.
    let (mut r, asha, asha_pk, _, _) = asha_and_bala();
    let upper = pk(&device_key_for_name("chirag")).to_uppercase();
    let add = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-chirag", data(&[("member", json!("chirag")), ("key", json!(upper))]), 0);
    assert_eq!(r.receive(add), ReceiveResult::Rejected);
}

#[test]
fn optional_note_is_bounded_and_ignored_by_duplicate_check() {
    // Simulator 23a/23c (v1.2).
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let with_note = |note: serde_json::Value| {
        let mut d = expense(&[("asha", 500)], &[("bala", 500)]);
        d.insert("note".into(), note);
        d
    };
    let ok = r.make(&asha, &asha_pk, "EXPENSE", "n1", with_note(json!("Chai \u{2615} at T\u{e1}pri")), 0);
    assert_eq!(r.receive(ok), ReceiveResult::Stored);
    let max = r.make(&asha, &asha_pk, "EXPENSE", "n2", with_note(json!("\u{20b9}".repeat(200))), 0);
    assert_eq!(r.receive(max), ReceiveResult::Stored, "200 chars is fine even at 3 bytes each");
    for (obj, bad) in [("n3", json!("")), ("n4", json!("x".repeat(201))), ("n5", json!(7))] {
        let e = r.make(&asha, &asha_pk, "EXPENSE", obj, with_note(bad), 0);
        assert_eq!(r.receive(e), ReceiveResult::Rejected, "{obj}");
    }
    let mut other_key = expense(&[("asha", 500)], &[("bala", 500)]);
    other_key.insert("memo".into(), json!("x"));
    let e = r.make(&asha, &asha_pk, "EXPENSE", "n6", other_key, 0);
    assert_eq!(r.receive(e), ReceiveResult::Rejected, "only `note` may be added");

    // Two concurrent payments of the same pair and amount, one with a note: still flagged.
    let mut r2 = Replica::new(asha_pk.clone(), "asha", group_id(&asha_pk));
    for env in r.envelopes() {
        r2.receive(env.clone());
    }
    let mut noted = pay("bala", "asha", 1000);
    noted.insert("note".into(), json!("UPI"));
    let p1 = r.make(&bala, &bala_pk, "PAY", "p1", noted, 0);
    let p2 = r2.make(&asha, &asha_pk, "PAY", "p2", pay("bala", "asha", 1000), 0);
    assert_eq!(r.receive(p1), ReceiveResult::Stored);
    assert_eq!(r.receive(p2), ReceiveResult::Stored);
    let st = r.state();
    assert_eq!(st.duplicates, vec![["p1".to_string(), "p2".to_string()]]);
    // bala owed 500 + 500 on n1/n2, then both 1000 payments count: -1000 + 2000.
    assert_eq!(st.net.get("bala"), Some(&1000));
}

#[test]
fn removal_stops_writing_and_new_charges_but_keeps_debts_settleable() {
    // Simulator 24a-24d (v1.3).
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let rm = |r: &Replica, k: &SigningKey, pk: &str, who: &str| r.make(k, pk, "REMOVE_MEMBER", &format!("r-{who}"), data(&[("member", json!(who))]), 0);
    // bala owes asha 500 before being removed
    let lunch = r.make(&asha, &asha_pk, "EXPENSE", "lunch", expense(&[("asha", 500)], &[("bala", 500)]), 0);
    assert_eq!(r.receive(lunch), ReceiveResult::Stored);

    assert_eq!(r.receive(rm(&r, &bala, &bala_pk, "asha")), ReceiveResult::Rejected, "only the creator removes");
    assert_eq!(r.receive(rm(&r, &asha, &asha_pk, "asha")), ReceiveResult::Rejected, "never the creator");
    assert_eq!(r.receive(rm(&r, &asha, &asha_pk, "zed")), ReceiveResult::Rejected, "only members");
    assert_eq!(r.receive(rm(&r, &asha, &asha_pk, "bala")), ReceiveResult::Stored);
    assert!(r.removed_members().contains("bala"));

    let w = r.make(&bala, &bala_pk, "NOTE", "n-1", data(&[("text", json!("hi"))]), 0);
    assert_eq!(r.receive(w), ReceiveResult::Rejected, "removed people write nothing");
    let charge = r.make(&asha, &asha_pk, "EXPENSE", "new", expense(&[("asha", 100)], &[("bala", 100)]), 0);
    assert_eq!(r.receive(charge), ReceiveResult::Rejected, "no new charges");
    let keep = r.make(&asha, &asha_pk, "CORRECT", "lunch", expense(&[("asha", 400)], &[("bala", 400)]), 0);
    assert_eq!(r.receive(keep), ReceiveResult::Stored, "an existing expense may keep them");
    let settle = r.make(&asha, &asha_pk, "PAY", "p", pay("bala", "asha", 400), 0);
    assert_eq!(r.receive(settle), ReceiveResult::Stored, "debts can still be settled");
    assert_eq!(r.state().net.get("bala"), Some(&0));
}

#[test]
fn notes_are_author_owned_and_never_touch_money() {
    // Simulator 25a-25b (v1.3).
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let note = r.make(&bala, &bala_pk, "NOTE", "n-1", data(&[("text", json!("Rent due on the 5th"))]), 0);
    assert_eq!(r.receive(note), ReceiveResult::Stored);
    for (obj, text) in [("n-2", json!("")), ("n-3", json!("x".repeat(1001)))] {
        let e = r.make(&bala, &bala_pk, "NOTE", obj, data(&[("text", text)]), 0);
        assert_eq!(r.receive(e), ReceiveResult::Rejected, "{obj}");
    }
    let other = r.make(&asha, &asha_pk, "VOID_NOTE", "n-1", BTreeMap::new(), 0);
    assert_eq!(r.receive(other), ReceiveResult::Rejected, "only the author");
    let money = r.make(&asha, &asha_pk, "EXPENSE", "n-1", expense(&[("asha", 10)], &[("bala", 10)]), 0);
    assert_eq!(r.receive(money), ReceiveResult::Rejected, "a note object can't become money");
    let mine = r.make(&bala, &bala_pk, "VOID_NOTE", "n-1", BTreeMap::new(), 0);
    assert_eq!(r.receive(mine), ReceiveResult::Stored);
    let st = r.state();
    assert!(st.conflicts.is_empty());
    assert!(st.net.values().all(|v| *v == 0));
}

#[test]
fn ghosts_are_run_by_the_creator_until_assigned_to_a_member() {
    // Simulator 26a-26f (v1.4).
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let ghost = |r: &Replica, k: &SigningKey, pk: &str, who: &str, obj: &str| {
        r.make(k, pk, "ADD_GHOST", obj, data(&[("member", json!(who))]), 0)
    };
    let assign = |r: &Replica, k: &SigningKey, pk: &str, who: &str, to: &str, obj: &str| {
        r.make(k, pk, "ASSIGN_GHOST", obj, data(&[("member", json!(who)), ("to", json!(to))]), 0)
    };
    assert_eq!(r.receive(ghost(&r, &bala, &bala_pk, "x", "g-x")), ReceiveResult::Rejected, "only the creator adds ghosts");
    assert_eq!(r.receive(ghost(&r, &asha, &asha_pk, "bala", "g-b")), ReceiveResult::Rejected, "not a member's name");
    assert_eq!(r.receive(ghost(&r, &asha, &asha_pk, "raj", "g-raj")), ReceiveResult::Stored);
    assert_eq!(r.receive(ghost(&r, &asha, &asha_pk, "raj", "g-raj2")), ReceiveResult::Rejected, "once per name");

    // bala charges the ghost; asha (creator) speaks for it, bala only for himself
    let cab = r.make(&bala, &bala_pk, "EXPENSE", "cab", expense(&[("raj", 600)], &[("bala", 600)]), 0);
    assert_eq!(r.receive(cab), ReceiveResult::Stored);
    let solo = r.make(&bala, &bala_pk, "EXPENSE", "solo", expense(&[("raj", 100)], &[("raj", 100)]), 0);
    assert_eq!(r.receive(solo), ReceiveResult::Stored, "anyone may charge a ghost");
    let b_void = r.make(&bala, &bala_pk, "VOID", "solo", BTreeMap::new(), 0);
    assert_eq!(r.receive(b_void), ReceiveResult::Rejected, "bala isn't involved in a ghost-only item");
    let p = r.make(&asha, &asha_pk, "PAY", "p-raj", pay("bala", "raj", 250), 0);
    assert_eq!(r.receive(p), ReceiveResult::Stored, "the creator records a ghost's payment");
    assert_eq!(r.state().net.get("raj"), Some(&(600 - 250)));

    // assign raj to bala: raj's money folds into bala's, and bala now speaks for it
    assert_eq!(r.receive(assign(&r, &bala, &bala_pk, "raj", "bala", "a-1")), ReceiveResult::Rejected, "only the creator");
    assert_eq!(r.receive(assign(&r, &asha, &asha_pk, "raj", "zed", "a-2")), ReceiveResult::Rejected, "only to a member");
    assert_eq!(r.receive(assign(&r, &asha, &asha_pk, "sam", "bala", "a-3")), ReceiveResult::Rejected, "only a ghost");
    let before = r.state().net;
    assert_eq!(r.receive(assign(&r, &asha, &asha_pk, "raj", "bala", "a-4")), ReceiveResult::Stored);
    assert_eq!(r.receive(assign(&r, &asha, &asha_pk, "raj", "asha", "a-5")), ReceiveResult::Rejected, "only once");
    let readd = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-raj", data(&[("member", json!("raj")), ("key", json!("a".repeat(64)))]), 0);
    assert_eq!(r.receive(readd), ReceiveResult::Rejected, "a handed-over ghost's name stays reserved");
    let st = r.state();
    assert!(!st.net.contains_key("raj"));
    assert_eq!(st.net["bala"], before["bala"] + before["raj"]);
    assert_eq!(st.net.values().sum::<i64>(), 0);
    assert_eq!(r.ghost_members().get("raj"), Some(&Some("bala".to_string())));

    let new = r.make(&asha, &asha_pk, "EXPENSE", "new", expense(&[("raj", 100)], &[("asha", 100)]), 0);
    assert_eq!(r.receive(new), ReceiveResult::Rejected, "no new entries name an assigned ghost");
    let a_void = r.make(&asha, &asha_pk, "VOID", "solo", BTreeMap::new(), 0);
    assert_eq!(r.receive(a_void), ReceiveResult::Rejected, "the creator no longer speaks for it");
    let b_void = r.make(&bala, &bala_pk, "VOID", "solo", BTreeMap::new(), 0);
    assert_eq!(r.receive(b_void), ReceiveResult::Stored, "the member does");
}

#[test]
fn joining_under_a_ghosts_name_claims_it() {
    // Simulator 26g (v1.4).
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let g = r.make(&asha, &asha_pk, "ADD_GHOST", "g-raj", data(&[("member", json!("raj"))]), 0);
    assert_eq!(r.receive(g), ReceiveResult::Stored);
    let cab = r.make(&bala, &bala_pk, "EXPENSE", "cab", expense(&[("raj", 600)], &[("bala", 600)]), 0);
    assert_eq!(r.receive(cab), ReceiveResult::Stored);
    let before = r.state().net;
    let raj = device_key_for_name("raj");
    let raj_pk = pk(&raj);
    let join = r.make(&asha, &asha_pk, "ADD_MEMBER", "m-raj", data(&[("member", json!("raj")), ("key", json!(raj_pk))]), 0);
    assert_eq!(r.receive(join), ReceiveResult::Stored, "raj joins as the ghost raj");
    assert_eq!(r.state().net, before, "nothing moves: the history already names them");
    let mine = r.make(&raj, &raj_pk, "VOID", "cab", BTreeMap::new(), 0);
    assert_eq!(r.receive(mine), ReceiveResult::Stored, "raj now speaks for their own items");
    let new = r.make(&bala, &bala_pk, "EXPENSE", "new", expense(&[("raj", 50)], &[("bala", 50)]), 0);
    assert_eq!(r.receive(new), ReceiveResult::Stored, "and the name stays in use");
}

#[test]
fn items_must_add_up_to_the_split_person_by_person() {
    // Simulator 27a (v1.5): sub-items are optional, labelled, and together exactly owed_by.
    let (mut r, asha, asha_pk, _, _) = asha_and_bala();
    let with_items = |items: serde_json::Value| {
        let mut d = expense(&[("asha", 900)], &[("asha", 500), ("bala", 400)]);
        d.insert("items".into(), items);
        d
    };
    let ok = json!([["Paneer", [["asha", 300], ["bala", 300]]], ["Lassi", [["asha", 200]]], ["Tip", [["bala", 100]]]]);
    let e = r.make(&asha, &asha_pk, "EXPENSE", "i1", with_items(ok.clone()), 0);
    assert_eq!(r.receive(e), ReceiveResult::Stored);
    let one = |label: &str| json!([label, [["asha", 500], ["bala", 400]]]);
    let bad = [
        ("sums differ", json!([["Paneer", [["asha", 500], ["bala", 300]]]])),
        ("same total, wrong person", json!([["A", [["asha", 400], ["bala", 500]]]])),
        ("a name not in the split", json!([["A", [["asha", 500]]], ["B", [["bala", 300], ["chirag", 100]]]])),
        ("empty list", json!([])),
        ("empty label", json!([one("")])),
        ("label too long", json!([one(&"x".repeat(81))])),
        ("unsorted side", json!([["A", [["bala", 400], ["asha", 500]]]])),
        ("zero amount", json!([["A", [["asha", 500], ["bala", 400]]], ["B", [["asha", 0]]]])),
        ("not a pair", json!([["A"]])),
        ("too many", json!(vec![one("A"); 101])),
    ];
    for (i, (why, items)) in bad.into_iter().enumerate() {
        let e = r.make(&asha, &asha_pk, "EXPENSE", &format!("b{i}"), with_items(items), 0);
        assert_eq!(r.receive(e), ReceiveResult::Rejected, "{why}");
    }
    let mut paid = pay("bala", "asha", 500);
    paid.insert("items".into(), ok);
    let e = r.make(&asha, &asha_pk, "PAY", "p", paid, 0);
    assert_eq!(r.receive(e), ReceiveResult::Rejected, "payments are never itemised");
    // 80 chars, at 3 bytes each, is still fine.
    let e = r.make(&asha, &asha_pk, "EXPENSE", "i2", with_items(json!([one(&"\u{20b9}".repeat(80))])), 0);
    assert_eq!(r.receive(e), ReceiveResult::Stored);
    assert_eq!(r.state().net.get("bala"), Some(&-800));
}

#[test]
fn an_expense_date_is_a_real_day_close_to_when_it_was_added() {
    // Simulator 27c/27d (v1.5): "date" is a label, bounded against the entry's own time.
    assert_eq!(day_number("1970-01-01"), Some(0));
    assert_eq!(day_number("2025-12-05"), Some(20427));
    assert_eq!(day_number("2000-02-29"), Some(11016));
    assert_eq!(day_number("1969-12-31"), Some(-1));
    for bad in ["1900-02-29", "2025-02-29", "2025-04-31", "2025-13-01", "2025-00-10", "2025-1-01", "2025/01/01", "+025-01-01", "２０２５-12-05", ""] {
        assert_eq!(day_number(bad), None, "{bad}");
    }
    let (mut r, asha, asha_pk, _, _) = asha_and_bala();
    let t = 1_764_912_000_000; // 2025-12-05 05:20 UTC
    let dated = |date: serde_json::Value| {
        let mut d = expense(&[("asha", 100)], &[("bala", 100)]);
        d.insert("date".into(), date);
        d
    };
    let cases = [
        ("2025-12-05", true), ("2025-12-01", true), ("2025-12-06", true), ("2024-12-04", true),
        ("2000-01-01", true), ("2025-12-07", false), ("1999-12-31", false), ("2025-02-29", false), ("05-12-2025", false),
    ];
    for (i, (date, ok)) in cases.into_iter().enumerate() {
        let e = r.make(&asha, &asha_pk, "EXPENSE", &format!("d{i}"), dated(json!(date)), t);
        assert_eq!(r.receive(e) == ReceiveResult::Stored, ok, "{date}");
    }
    let e = r.make(&asha, &asha_pk, "EXPENSE", "n", dated(json!(20427)), t);
    assert_eq!(r.receive(e), ReceiveResult::Rejected, "not a string");
    let e = r.make(&asha, &asha_pk, "EXPENSE", "early", dated(json!("2000-01-02")), 946_684_800_000 - DAY_MS / 2);
    assert_eq!(r.receive(e), ReceiveResult::Rejected, "an entry made before 2000-01-01 can't be dated the day after");
    // an edit years later keeps the old date: the check reads only the edit itself
    let e = r.make(&asha, &asha_pk, "CORRECT", "d0", dated(json!("2025-12-05")), t + 3 * 365 * DAY_MS);
    assert_eq!(r.receive(e), ReceiveResult::Stored);
    let mut paid = pay("bala", "asha", 100);
    paid.insert("date".into(), json!("2025-12-05"));
    let e = r.make(&asha, &asha_pk, "PAY", "p", paid, t);
    assert_eq!(r.receive(e), ReceiveResult::Rejected, "payments aren't dated");
    assert_eq!(r.state().net.get("bala"), Some(&-500), "the date never changes balances");
}

#[test]
fn entries_from_a_newer_app_name_their_author_instead_of_failing_silently() {
    let (mut r, asha, asha_pk, bala, bala_pk) = asha_and_bala();
    let stranger = device_key_for_name("zed");
    let zed_pk = pk(&stranger);

    // An ordinary entry: nothing flagged.
    let ok = r.make(&bala, &bala_pk, "PAY", "p-1", pay("bala", "asha", 100), 0);
    assert_eq!(r.receive(ok), ReceiveResult::Stored);
    assert!(r.newer_authors().is_empty());

    // A malformed entry of a kind this version knows (bad value, no new keys) is plain junk.
    let junk = r.make(&bala, &bala_pk, "PAY", "p-2", data(&[("from", json!("bala")), ("to", json!("bala")), ("amount", json!(1))]), 0);
    assert_eq!(r.receive(junk), ReceiveResult::Rejected);
    assert!(r.newer_authors().is_empty());

    // A field this version doesn't know, from a member: a newer app wrote it.
    let mut extra = pay("bala", "asha", 200);
    extra.insert("currency".into(), json!("EUR"));
    let newer = r.make(&bala, &bala_pk, "PAY", "p-3", extra, 0);
    assert_eq!(r.receive(newer), ReceiveResult::Rejected);
    assert_eq!(r.newer_authors(), vec![bala_pk.clone()]);

    // A kind this version doesn't know, from a member.
    let kind = r.make(&asha, &asha_pk, "RENAME_GROUP", "g", data(&[("name", json!("Trip"))]), 0);
    assert_eq!(r.receive(kind), ReceiveResult::Rejected);
    let mut both = vec![asha_pk.clone(), bala_pk.clone()];
    both.sort();
    assert_eq!(r.newer_authors(), both);

    // A signed entry from someone outside the group can't raise the alarm.
    let outsider = r.make(&stranger, &zed_pk, "RENAME_GROUP", "g2", data(&[("name", json!("x"))]), 0);
    assert_eq!(r.receive(outsider), ReceiveResult::Rejected);
    assert_eq!(r.newer_authors(), both);
}

#[test]
fn two_members_claiming_one_key_at_once_mean_the_same_person_on_every_phone() {
    let (asha, bala, chirag) = (device_key_for_name("asha"), device_key_for_name("bala"), device_key_for_name("chirag"));
    let (asha_pk, bala_pk, chirag_pk) = (pk(&asha), pk(&bala), pk(&chirag));
    let shared = pk(&device_key_for_name("shared"));
    let gid = group_id(&asha_pk);
    let mut base = vec![];
    let mut a = Replica::new(asha_pk.clone(), "asha", gid.clone());
    for (n, k) in [("bala", &bala_pk), ("chirag", &chirag_pk)] {
        let e = a.make(&asha, &asha_pk, "ADD_MEMBER", &format!("m-{n}"), data(&[("member", json!(n)), ("key", json!(k))]), 0);
        assert_eq!(a.receive(e.clone()), ReceiveResult::Stored);
        base.push(e);
    }
    // neither has seen the other's claim
    let mine = a.make(&bala, &bala_pk, "ADD_DEVICE", "d-1", data(&[("member", json!("bala")), ("key", json!(shared))]), 0);
    let theirs = a.make(&chirag, &chirag_pk, "ADD_DEVICE", "d-2", data(&[("member", json!("chirag")), ("key", json!(shared))]), 0);
    let first = if mine.id < theirs.id { "bala" } else { "chirag" };
    for order in [[&mine, &theirs], [&theirs, &mine]] {
        let mut r = Replica::new(asha_pk.clone(), "asha", gid.clone());
        for e in base.iter().chain(order) {
            assert_eq!(r.receive(e.clone()), ReceiveResult::Stored);
        }
        assert_eq!(r.member_keys()[&shared], first);
    }
}

#[test]
fn a_long_history_arriving_backwards_settles() {
    let asha = device_key_for_name("asha");
    let asha_pk = pk(&asha);
    let gid = group_id(&asha_pk);
    let mut a = Replica::new(asha_pk.clone(), "asha", gid.clone());
    for n in 0..600 {
        let e = a.make(&asha, &asha_pk, "EXPENSE", &format!("e-{n}"), expense(&[("asha", 100)], &[("asha", 100)]), n);
        assert_eq!(a.receive(e), ReceiveResult::Stored);
    }
    let mut b = Replica::new(asha_pk, "asha", gid);
    for e in a.envelopes().into_iter().rev() {
        b.receive(e.clone());
    }
    assert_eq!(b.waiting_count(), 0);
    assert_eq!(b.heads_all(), a.heads_all());
    assert_eq!(b.envelopes().len(), 600);
}

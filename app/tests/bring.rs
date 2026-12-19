//! Bringing a group over from another app, through the same API the app uses. Reading that
//! app's file is a plugin's job (android/plugins); here its items arrive as plain data.

use dac::bring::{BroughtGroup, BroughtItem};
use dac::ledger::{ActivityKind, Ledger};
use dac::Share;
use std::collections::BTreeMap;
use std::sync::Arc;

type Side<'a> = &'a [(&'a str, i64)];

fn side(v: Side) -> Vec<Share> {
    v.iter().map(|(n, a)| Share { name: n.to_string(), amount: *a }).collect()
}
fn expense(day: &str, note: &str, paid: Side, owed: Side) -> BroughtItem {
    BroughtItem { note: Some(note.into()), day: (!day.is_empty()).then(|| day.into()), payment: false, paid_by: side(paid), owed_by: side(owed) }
}
fn payment(day: &str, from: &str, to: &str, amount: i64) -> BroughtItem {
    BroughtItem { note: None, day: Some(day.into()), payment: true, paid_by: side(&[(from, amount)]), owed_by: side(&[(to, amount)]) }
}
fn group(currency: &str, people: &[&str], items: Vec<BroughtItem>) -> BroughtGroup {
    BroughtGroup { currency: currency.into(), people: people.iter().map(|p| p.to_string()).collect(), items }
}

fn trip() -> Vec<BroughtGroup> {
    vec![
        group(
            "INR",
            &["Asha Rao", "Bala", "Chirag"],
            vec![
                expense("2024-05-01", "Dinner", &[("Asha Rao", 9000)], &[("Asha Rao", 3000), ("Bala", 3000), ("Chirag", 3000)]),
                expense("2024-05-01", "Cab", &[("Bala", 4000)], &[("Chirag", 4000)]),
                expense("2024-05-03", "Villa", &[("Asha Rao", 7500), ("Bala", 7500)], &[("Asha Rao", 5000), ("Bala", 5000), ("Chirag", 5000)]),
                payment("2024-05-04", "Bala", "Asha Rao", 1000),
            ],
        ),
        group("EUR", &["Asha Rao", "Bala"], vec![expense("2024-05-05", "Museum", &[("Asha Rao", 2000)], &[("Asha Rao", 1000), ("Bala", 1000)])]),
    ]
}

fn open(dir: &tempfile::TempDir, name: &str) -> Arc<Ledger> {
    Ledger::open(dir.path().join(name).to_string_lossy().to_string()).unwrap()
}
fn bring(l: &Ledger, me: &str, my_name: &str, groups: Vec<BroughtGroup>) -> Result<Vec<String>, dac::DacError> {
    l.bring_over("Elsewhere".into(), "Goa".into(), me.into(), my_name.into(), groups)
}
fn net(l: &Ledger, gid: &str) -> BTreeMap<String, i64> {
    l.detail(gid.to_string()).unwrap().members.into_iter().map(|m| (m.name, m.net)).collect()
}
fn nets(v: Side) -> BTreeMap<String, i64> {
    v.iter().map(|(n, a)| (n.to_string(), *a)).collect()
}

#[test]
fn a_group_comes_over_whole() {
    let dir = tempfile::tempdir().unwrap();
    let l = open(&dir, "a.db");
    let before = dac::ledger::now_ms();
    let ids = bring(&l, "Asha Rao", "Asha", trip()).unwrap();
    assert_eq!(ids.len(), 2);
    // a payment has only its day, so the ledger gives that and no made-up time
    assert_eq!(l.ledger(ids[0].clone(), "Bala".into()).unwrap().sent_items[0].date.as_deref(), Some("2024-05-04"));
    let check = |l: &Ledger| {
        assert_eq!(net(l, &ids[0]), nets(&[("Asha", 7500), ("Bala", 4500), ("Chirag", -12000)]));
        assert_eq!(net(l, &ids[1]), nets(&[("Asha", 1000), ("Bala", -1000)]));
        let d = l.detail(ids[0].clone()).unwrap();
        assert_eq!((d.summary.name.as_str(), d.summary.currency.as_str(), d.summary.my_name.as_str(), d.summary.is_creator), ("Goa", "INR", "Asha", true));
        assert_eq!(d.notes[0].text, "Brought over from Elsewhere: 3 expenses and 1 payment, 1 May 2024 to 4 May 2024.");
        let money: Vec<_> = d.activity.iter().filter(|a| matches!(a.kind, ActivityKind::Expense | ActivityKind::Payment)).collect();
        // newest first, in the order given within a day, each on its own day...
        assert_eq!(money.iter().map(|a| a.note.as_deref().unwrap_or("-")).collect::<Vec<_>>(), ["-", "Villa", "Cab", "Dinner"]);
        assert_eq!(money.iter().map(|a| a.created_ms.div_euclid(86_400_000) - 19_844).collect::<Vec<_>>(), [3, 2, 0, 0]);
        // ...while saying when it was really added
        assert!(money.iter().all(|a| a.brought_ms.is_some_and(|t| t >= before) && !a.edited && a.time_ms == a.created_ms));
        assert_eq!(money[1].paid_by.len(), 2);
        assert_eq!(l.groups().unwrap().iter().map(|g| g.name.clone()).collect::<Vec<_>>(), ["Goa", "Goa EUR"]);
        assert!(d.activity.iter().filter(|a| matches!(a.kind, ActivityKind::Ghost)).all(|a| a.brought_ms.is_none() && a.created_ms >= before));
    };
    check(&l);
    drop(l);
    check(&open(&dir, "a.db"));
}

/// The friends join later, under the names they have here, and the history is theirs.
#[test]
fn a_friend_joins_and_takes_over_their_history() {
    let dir = tempfile::tempdir().unwrap();
    let (a, b) = (open(&dir, "a.db"), open(&dir, "b.db"));
    let gid = bring(&a, "Asha Rao", "Asha", trip()).unwrap().remove(0);
    b.join_group(a.invite_code(gid.clone()).unwrap(), "Bala".into()).unwrap();
    a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
    b.import_updates(a.export_updates(gid.clone()).unwrap()).unwrap();
    assert_eq!(net(&b, &gid), net(&a, &gid));
    let d = b.detail(gid.clone()).unwrap();
    assert_eq!((d.summary.my_net, d.waiting), (4500, 0));
    // an edit counts from when it's made; both payers are kept
    let villa = d.activity.iter().find(|x| x.note.as_deref() == Some("Villa")).unwrap();
    b.save_expense(gid.clone(), Some(villa.obj.clone()), Some("Villa".into()), side(&[("Asha", 10000), ("Bala", 5000)]), villa.owed_by.clone(), vec![], villa.date.clone()).unwrap();
    a.import_updates(b.export_updates(gid.clone()).unwrap()).unwrap();
    assert_eq!(net(&a, &gid), nets(&[("Asha", 10000), ("Bala", 2000), ("Chirag", -12000)]));
    let v = a.detail(gid.clone()).unwrap().activity.into_iter().find(|x| x.obj == villa.obj).unwrap();
    assert!(v.edited && v.time_ms > v.created_ms && v.created_ms == villa.created_ms);
    // and what was paid back can be put right too
    let pay = a.detail(gid.clone()).unwrap().activity.into_iter().find(|x| matches!(x.kind, ActivityKind::Payment)).unwrap();
    b.delete_item(gid.clone(), pay.obj).unwrap();
    assert_eq!(net(&b, &gid)["Bala"], 1000);
}

/// A plugin is trusted with nothing: what it hands over is checked like anything typed.
#[test]
fn what_makes_no_sense_is_refused_whole() {
    let dir = tempfile::tempdir().unwrap();
    let l = open(&dir, "a.db");
    let ok = || expense("2024-05-01", "Tea", &[("A", 200)], &[("A", 100), ("B", 100)]);
    let one = |item| vec![group("INR", &["A", "B"], vec![ok(), item])];
    let many = |n: usize| vec![group("INR", &["A", "B"], vec![ok(); n])];
    let huge = 1_000_000_000_001;
    for (why, groups) in [
        ("nothing", vec![]),
        ("no items", vec![group("INR", &["A", "B"], vec![])]),
        ("too many items", many(20_001)),
        ("currency", vec![group("Rs", &["A", "B"], vec![ok()])]),
        ("a good group then a bad one", vec![group("INR", &["A", "B"], vec![ok()]), group("EUR", &["A", "B"], vec![expense("", "x", &[("A", 2)], &[("B", 1)])])]),
        ("twins", vec![group("INR", &["A", "B", "b"], vec![ok()])]),
        ("blank person", vec![group("INR", &["A", "B", " "], vec![ok()])]),
        ("doesn't add up", one(expense("2024-05-01", "x", &[("A", 200)], &[("B", 100)]))),
        ("a stranger", one(expense("2024-05-01", "x", &[("A", 200)], &[("C", 200)]))),
        ("negative", one(expense("2024-05-01", "x", &[("A", -200)], &[("B", -200)]))),
        ("no one paid", one(expense("2024-05-01", "x", &[], &[]))),
        ("too large", one(expense("2024-05-01", "x", &[("A", huge)], &[("B", huge)]))),
        ("overflow", one(expense("2024-05-01", "x", &[("A", i64::MAX), ("A", i64::MAX)], &[("B", 1)]))),
        ("not a day", one(expense("2024-02-31", "x", &[("A", 200)], &[("B", 200)]))),
        ("still to come", one(expense("2199-01-01", "x", &[("A", 200)], &[("B", 200)]))),
        ("a long note", one(expense("2024-05-01", &"x".repeat(201), &[("A", 200)], &[("B", 200)]))),
        ("paid to oneself", one(payment("2024-05-01", "A", "A", 100))),
        ("a payment to two", one(BroughtItem { payment: true, ..ok() })),
    ] {
        assert!(bring(&l, "A", "A", groups).is_err(), "{why}");
        assert!(l.groups().unwrap().is_empty(), "{why}: nothing half made");
    }
    assert!(bring(&l, "A", "b", one(ok())).unwrap_err().to_string().contains("someone else"));
    assert!(bring(&l, "A", " ", one(ok())).is_err());
    assert!(l.groups().unwrap().is_empty());
    // no date and no description are fine
    assert_eq!(bring(&l, "A", "A", one(expense("", "", &[("A", 200)], &[("B", 200)]))).unwrap().len(), 1);
}

#[test]
fn a_long_history_comes_over_quickly() {
    let dir = tempfile::tempdir().unwrap();
    let l = open(&dir, "big.db");
    let items = (0..5000)
        .map(|i| expense(&format!("20{:02}-{:02}-{:02}", 10 + i / 360, 1 + i / 30 % 12, 1 + i % 28), &format!("Item {i}"), &[("A", 400)], &[("A", 100), ("B", 100), ("C", 100), ("D", 100)]))
        .collect();
    let t = std::time::Instant::now();
    let gid = bring(&l, "A", "A", vec![group("USD", &["A", "B", "C", "D"], items)]).unwrap().remove(0);
    let took = t.elapsed();
    println!("5,000 items in {took:?}");
    assert_eq!(net(&l, &gid)["A"], 1_500_000);
    assert!(took.as_secs() < 60);
}

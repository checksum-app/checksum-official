//! End to end through the public API: two (or three) "phones", each its own SQLite file,
//! syncing through real encrypted SyncSessions with frames passed in memory.

use dac::ledger::{split_amount, ActivityKind, Share, SubItem, SyncStatus};
use dac::{Ledger, SyncSession};
use std::sync::Arc;

fn share(name: &str, amount: i64) -> Share {
    Share { name: name.into(), amount }
}

/// Run a session to completion, like two sockets would. Returns (initiator, responder).
fn sync(initiator: &Arc<Ledger>, responder: &Arc<Ledger>, gid: &str) -> (Arc<SyncSession>, Arc<SyncSession>) {
    let a = initiator.clone().sync_initiator(gid.into()).unwrap();
    let b = responder.clone().sync_responder();
    let mut to_b = a.start().unwrap();
    let mut to_a = b.start().unwrap();
    for _ in 0..1000 {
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

fn net(l: &Ledger, gid: &str, name: &str) -> i64 {
    l.detail(gid.into()).unwrap().members.iter().find(|m| m.name == name).map(|m| m.net).unwrap_or(0)
}

#[test]
fn invite_join_approve_spend_settle_and_reopen() {
    let dir = tempfile::tempdir().unwrap();
    let path = |n: &str| dir.path().join(n).to_string_lossy().to_string();
    let asha = Ledger::open(path("asha.db")).unwrap();
    let bala = Ledger::open(path("bala.db")).unwrap();

    let gid = asha.create_group("Goa trip".into(), "asha".into(), "INR".into()).unwrap();
    let invite = asha.invite_code(gid.clone()).unwrap();
    assert_eq!(bala.join_group(invite.clone(), "bala".into()).unwrap(), gid);
    assert!(bala.join_group(invite, "bala".into()).is_err(), "joining twice");
    let g = &bala.groups().unwrap()[0];
    assert!(!g.is_member && g.name == "Goa trip");
    assert!(bala.add_payment(gid.clone(), "bala".into(), "asha".into(), 100, None).is_err(), "not a member yet");

    // First sync carries bala's join request to asha (the creator).
    sync(&bala, &asha, &gid);
    let req = asha.detail(gid.clone()).unwrap().join_requests;
    assert_eq!(req.len(), 1);
    assert_eq!(req[0].name, "bala");
    asha.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    assert!(asha.detail(gid.clone()).unwrap().join_requests.is_empty());

    // asha pays 3000.00 for dinner split two ways.
    let split = split_amount(300000, vec!["bala".into(), "asha".into()], vec![1, 1]).unwrap();
    asha.add_expense(gid.clone(), Some("Dinner at Fisherman's Wharf".into()), vec![share("asha", 300000)], split).unwrap();

    {
        let (s1, s2) = sync(&asha, &bala, &gid);
        assert_eq!((s1.summary().sent, s2.summary().received), (2, 2), "ADD_MEMBER + EXPENSE");
    }
    assert!(bala.groups().unwrap()[0].is_member);
    assert_eq!(net(&bala, &gid, "bala"), -150000);
    let act = bala.detail(gid.clone()).unwrap().activity;
    let dinner = act.iter().find(|a| matches!(a.kind, ActivityKind::Expense)).unwrap();
    assert_eq!((dinner.note.as_deref(), dinner.my_delta, dinner.author.as_str()), (Some("Dinner at Fisherman's Wharf"), -150000, "asha"));

    bala.add_payment(gid.clone(), "bala".into(), "asha".into(), 150000, Some("UPI".into())).unwrap();
    sync(&bala, &asha, &gid);
    assert_eq!(net(&asha, &gid, "asha"), 0);
    assert_eq!(net(&asha, &gid, "bala"), 0);
    assert!(asha.detail(gid.clone()).unwrap().suggestions.is_empty());

    // A second sync has nothing to send.
    {
        let (s1, s2) = sync(&asha, &bala, &gid);
        assert_eq!((s1.summary().sent, s2.summary().sent), (0, 0));
    }

    // While it's open the database is its alone, and it keeps no index file beside it: with the
    // phone's storage full there'd be no room for one, and the app couldn't open at all.
    assert!(!dir.path().join("asha.db-shm").exists());

    // Reopen from disk: same balances, same activity. (The sessions held it too, so they're over.)
    let before = asha.detail(gid.clone()).unwrap();
    drop(asha);
    let asha = Ledger::open(path("asha.db")).unwrap();
    let after = asha.detail(gid.clone()).unwrap();
    assert_eq!(after.activity.len(), before.activity.len());
    assert_eq!(net(&asha, &gid, "bala"), 0);
    assert!(after.summary.is_creator && after.summary.is_member);
}

#[test]
fn member_card_offline_conflict_and_resolution() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala, chirag) = (mem(), mem(), mem());
    let gid = asha.create_group("Flat".into(), "asha".into(), "INR".into()).unwrap();
    let inv = asha.invite_code(gid.clone()).unwrap();
    bala.join_group(inv.clone(), "bala".into()).unwrap();
    chirag.join_group(inv, "chirag".into()).unwrap();
    // In person: asha scans each joiner's card. No network needed for this step.
    assert_eq!(asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap(), "bala");
    assert_eq!(asha.accept_member_card(chirag.member_card(gid.clone()).unwrap()).unwrap(), "chirag");
    assert!(bala.accept_member_card(chirag.member_card(gid.clone()).unwrap()).is_err(), "only the creator adds people");

    let obj = asha.add_expense(gid.clone(), Some("Rent".into()), vec![share("asha", 900)], vec![share("asha", 300), share("bala", 300), share("chirag", 300)]).unwrap();
    sync(&bala, &asha, &gid);
    sync(&chirag, &asha, &gid);

    // Offline, asha and bala both edit the rent differently -> quarantined everywhere.
    asha.edit_expense(gid.clone(), obj.clone(), Some("Rent".into()), vec![share("asha", 1200)], vec![share("asha", 400), share("bala", 400), share("chirag", 400)]).unwrap();
    bala.edit_expense(gid.clone(), obj.clone(), Some("Rent (Nov)".into()), vec![share("asha", 600)], vec![share("asha", 200), share("bala", 200), share("chirag", 200)]).unwrap();
    sync(&asha, &bala, &gid);
    sync(&chirag, &asha, &gid);
    for l in [&asha, &bala, &chirag] {
        let d = l.detail(gid.clone()).unwrap();
        assert_eq!(d.summary.conflicts, 1);
        assert!(d.activity.iter().any(|a| a.obj == obj && a.conflicted && a.my_delta == 0));
        assert!(d.members.iter().all(|m| m.net == 0), "a quarantined expense counts for nobody");
    }
    assert_eq!(chirag.history(gid.clone(), obj.clone()).unwrap().iter().filter(|h| h.is_head).count(), 2);

    // chirag (involved) resolves it with one CORRECT that supersedes both heads.
    chirag.edit_expense(gid.clone(), obj.clone(), Some("Rent".into()), vec![share("asha", 900)], vec![share("asha", 300), share("bala", 300), share("chirag", 300)]).unwrap();
    sync(&chirag, &asha, &gid);
    sync(&bala, &asha, &gid);
    for l in [&asha, &bala, &chirag] {
        assert_eq!(l.detail(gid.clone()).unwrap().summary.conflicts, 0);
        assert_eq!(net(l, &gid, "asha"), 600);
    }

    // bala disputes it; asha can no longer charge bala on this object (objection lock).
    bala.delete_item(gid.clone(), obj.clone()).unwrap();
    sync(&bala, &asha, &gid);
    assert!(asha.edit_expense(gid.clone(), obj.clone(), None, vec![share("asha", 300)], vec![share("bala", 300)]).is_err());
    assert_eq!(net(&asha, &gid, "bala"), 0);
}

#[test]
fn strangers_and_garbage_are_turned_away() {
    let (a, b) = (Ledger::open(":memory:".into()).unwrap(), Ledger::open(":memory:".into()).unwrap());
    let ga = a.create_group("A".into(), "x".into(), "INR".into()).unwrap();
    b.create_group("B".into(), "y".into(), "INR".into()).unwrap();
    let init = a.clone().sync_initiator(ga).unwrap();
    let resp = b.clone().sync_responder();
    let frames = init.start().unwrap();
    assert!(resp.on_frame(frames[0].clone()).is_err(), "b doesn't have group A");
    assert!(b.clone().sync_responder().on_frame(b"hello".to_vec()).is_err());
    assert!(a.join_group("DAC1:garbage".into(), "z".into()).is_err());
    assert!(a.accept_member_card("not a card".into()).is_err());
}

#[test]
fn my_summary_adds_up_and_syncs_are_logged_by_name() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    let gid = asha.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    asha.add_expense(gid.clone(), Some("Hotel".into()), vec![share("asha", 1000)], vec![share("asha", 500), share("bala", 500)]).unwrap();
    sync(&bala, &asha, &gid);
    bala.add_expense(gid.clone(), Some("Cab".into()), vec![share("bala", 300)], vec![share("asha", 150), share("bala", 150)]).unwrap();
    bala.add_payment(gid.clone(), "bala".into(), "asha".into(), 100, None).unwrap();
    sync(&bala, &asha, &gid);

    let me = asha.detail(gid.clone()).unwrap().me;
    assert_eq!((me.paid, me.share, me.sent, me.received), (1000, 650, 0, 100));
    assert_eq!(me.net, 1000 - 650 - 100, "paid - share + sent(0) - received");
    assert_eq!(me.owed_to_me.len(), 1);
    assert_eq!((me.owed_to_me[0].name.as_str(), me.owed_to_me[0].amount), ("bala", 250));
    assert!(me.i_owe.is_empty());
    let bme = bala.detail(gid.clone()).unwrap().me;
    assert_eq!((bme.i_owe[0].name.as_str(), bme.i_owe[0].amount, bme.net), ("asha", 250, -250));

    for (l, other) in [(&asha, "bala"), (&bala, "asha")] {
        let d = l.detail(gid.clone()).unwrap();
        assert_eq!(d.syncs.len(), 1, "one row per peer, updated in place");
        assert_eq!((d.syncs[0].name.as_str(), d.syncs[0].via.as_str()), (other, "nearby"));
        assert!(d.summary.last_sync_ms > 0);
        assert_eq!(d.summary.last_sync_with.as_deref(), Some(other));
    }
}

#[test]
fn updates_files_carry_a_whole_remote_join_and_expenses() {
    // Everything over "WhatsApp": invite as text, updates as files. No live connection.
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala, eve) = (mem(), mem(), mem());
    let gid = asha.create_group("Flat".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();

    // bala's file carries the join request; asha approves; asha's file brings bala in.
    let s = asha.import_updates(bala.export_updates(gid.clone()).unwrap()).unwrap();
    assert_eq!((s.from_name.as_str(), s.received), ("bala", 0));
    let req = asha.detail(gid.clone()).unwrap().join_requests;
    asha.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    asha.add_expense(gid.clone(), Some("Rent".into()), vec![share("asha", 2000)], vec![share("asha", 1000), share("bala", 1000)]).unwrap();
    let file = asha.export_updates(gid.clone()).unwrap();
    let s = bala.import_updates(file.clone()).unwrap();
    assert_eq!((s.group_name.as_str(), s.from_name.as_str(), s.received), ("Flat", "asha", 2));
    assert_eq!(bala.import_updates(file.clone()).unwrap().received, 0, "importing twice is harmless");
    assert!(bala.groups().unwrap()[0].is_member);
    assert_eq!(bala.detail(gid.clone()).unwrap().me.net, -1000);
    assert_eq!(bala.detail(gid.clone()).unwrap().syncs[0].via, "file");

    // Not in the group, or a tampered file: refused, nothing changes.
    assert!(eve.import_updates(file.clone()).is_err());
    let mut bad = file.clone();
    let last = bad.len() - 1;
    bad[last] ^= 1;
    assert!(bala.import_updates(bad).is_err());
    assert!(bala.import_updates(b"hello".to_vec()).is_err());
}

#[test]
fn ledgers_explain_every_balance_and_mirror_each_other() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    let gid = asha.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    asha.add_expense(gid.clone(), Some("Hotel".into()), vec![share("asha", 1000)], vec![share("asha", 500), share("bala", 500)]).unwrap();
    asha.add_expense(gid.clone(), Some("Cab".into()), vec![share("asha", 301)], vec![share("asha", 150), share("bala", 151)]).unwrap();
    asha.add_payment(gid.clone(), "bala".into(), "asha".into(), 200, Some("UPI".into())).unwrap();

    let a = asha.ledger(gid.clone(), "asha".into()).unwrap();
    let b = asha.ledger(gid.clone(), "bala".into()).unwrap();
    assert!(a.is_me && !b.is_me);
    // Totals are the sums of their item lists.
    assert_eq!((a.paid, a.share, a.received), (1301, 650, 200));
    assert_eq!(a.paid_items.len(), 2);
    assert_eq!(a.received_items[0].with_name.as_deref(), Some("bala"));
    assert_eq!(b.sent_items.iter().map(|l| l.amount).sum::<i64>(), 200);
    // The pair balance is explained line by line and is the mirror image on both sides.
    let ab = &a.owed_to_me[0];
    assert_eq!((ab.name.as_str(), ab.amount), ("bala", 500 + 151 - 200));
    assert_eq!(ab.lines.iter().map(|l| l.amount).sum::<i64>(), ab.amount);
    assert_eq!(ab.lines.len(), 3);
    assert_eq!((b.i_owe[0].name.as_str(), b.i_owe[0].amount), ("asha", ab.amount));
    assert_eq!(a.net, ab.amount);
    assert!(asha.ledger(gid, "nobody".into()).is_err());
}

#[test]
fn sync_status_tracks_agreement_between_phones() {
    use dac::ledger::SyncStatus;
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala, chirag) = (mem(), mem(), mem());
    let gid = asha.create_group("Flat".into(), "asha".into(), "INR".into()).unwrap();
    let inv = asha.invite_code(gid.clone()).unwrap();
    for (l, n) in [(&bala, "bala"), (&chirag, "chirag")] {
        l.join_group(inv.clone(), n.into()).unwrap();
        asha.accept_member_card(l.member_card(gid.clone()).unwrap()).unwrap();
    }
    let status = |l: &Ledger, who: &str| l.detail(gid.clone()).unwrap().peers.into_iter().find(|p| p.name == who).unwrap().status;
    assert_eq!(status(&asha, "asha"), SyncStatus::Me);
    assert_eq!(status(&asha, "bala"), SyncStatus::Never);

    sync(&bala, &asha, &gid);
    assert_eq!(status(&asha, "bala"), SyncStatus::InSync);
    sync(&chirag, &asha, &gid); // nothing new from chirag: bala still agrees
    assert_eq!(status(&asha, "bala"), SyncStatus::InSync);
    chirag.add_expense(gid.clone(), Some("Milk".into()), vec![share("chirag", 60)], vec![share("chirag", 30), share("bala", 30)]).unwrap();
    sync(&chirag, &asha, &gid);
    assert_eq!(status(&asha, "chirag"), SyncStatus::InSync);
    // asha learned chirag's expense after syncing with bala: bala is behind now.
    assert_eq!(status(&asha, "bala"), SyncStatus::Behind);
    sync(&bala, &asha, &gid);
    assert_eq!(status(&asha, "bala"), SyncStatus::InSync);
    assert_eq!(status(&bala, "asha"), SyncStatus::InSync);

    // A new expense here: everyone is behind until they sync again.
    asha.add_expense(gid.clone(), None, vec![share("asha", 100)], vec![share("bala", 100)]).unwrap();
    assert_eq!(status(&asha, "bala"), SyncStatus::Behind);
    assert_eq!(status(&asha, "chirag"), SyncStatus::Behind);

    // Over a file: bala now holds everything asha has, so they agree.
    bala.import_updates(asha.export_updates(gid.clone()).unwrap()).unwrap();
    assert_eq!(status(&bala, "asha"), SyncStatus::InSync);
}

/// Who has an item is learned from syncing nearby and from what people wrote themselves, travels
/// no further than that, and is still known after the app is closed.
#[test]
fn each_item_says_whose_phones_have_it() {
    let dir = tempfile::tempdir().unwrap();
    let open = |n: &str| Ledger::open(dir.path().join(n).to_string_lossy().to_string()).unwrap();
    let (asha, bala, chirag) = (open("a.db"), open("b.db"), open("c.db"));
    let gid = asha.create_group("Flat".into(), "asha".into(), "INR".into()).unwrap();
    asha.add_ghost(gid.clone(), "Dev".into()).unwrap();
    for (l, n) in [(&bala, "bala"), (&chirag, "chirag")] {
        l.join_group(asha.invite_code(gid.clone()).unwrap(), n.into()).unwrap();
        asha.accept_member_card(l.member_card(gid.clone()).unwrap()).unwrap();
    }
    let has = |l: &Ledger, obj: &str| {
        let a = l.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == obj).unwrap();
        (a.has_it.join(" "), a.not_yet.join(" "))
    };
    let is = |a: &str, b: &str| (a.to_string(), b.to_string());

    let milk = asha.add_expense(gid.clone(), Some("Milk".into()), vec![share("asha", 60)], vec![share("bala", 30), share("Dev", 30)]).unwrap();
    assert_eq!(has(&asha, &milk), is("", "bala chirag"), "Dev has no phone to have it on");
    sync(&asha, &bala, &gid);
    assert_eq!(has(&asha, &milk), is("bala", "chirag"));
    assert_eq!(has(&bala, &milk), is("asha", "chirag"));

    // chirag gets it from bala. asha never met chirag, but sees something chirag wrote after it
    sync(&bala, &chirag, &gid);
    let tea = chirag.add_expense(gid.clone(), Some("Tea".into()), vec![share("chirag", 20)], vec![share("asha", 20)]).unwrap();
    sync(&chirag, &bala, &gid);
    assert_eq!(has(&asha, &milk), is("bala", "chirag"));
    sync(&bala, &asha, &gid);
    assert_eq!(has(&asha, &milk), is("bala chirag", ""));
    assert_eq!(has(&asha, &tea), is("bala chirag", ""));

    drop(asha);
    let asha = open("a.db");
    assert_eq!(has(&asha, &milk), is("bala chirag", ""));
    // someone removed isn't waited for
    asha.remove_member(gid.clone(), "chirag".into()).unwrap();
    assert_eq!(has(&asha, &milk), is("bala", ""));
}

#[test]
fn updates_travel_as_compact_text() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    let gid = asha.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    for i in 0..30 {
        asha.add_expense(gid.clone(), Some(format!("Item {i}")), vec![share("asha", 1000 + i)], vec![share("asha", 500), share("bala", 500 + i)]).unwrap();
    }
    let text = asha.export_updates_text(gid.clone()).unwrap();
    assert!(text.starts_with("DACU1:"));
    // 31 entries (a member + 30 expenses) of ~600 bytes each compress to a few KB.
    assert!(text.len() < 12_000, "{} chars", text.len());
    let s = bala.import_updates_text(format!("here you go:\n{text}\n(sent from my phone)")).unwrap();
    assert_eq!(s.received, 31);
    assert!(bala.import_updates_text("DACU1:abc".into()).is_err());
    let d = bala.detail(gid.clone()).unwrap();
    let first = d.activity.iter().find(|a| a.note.as_deref() == Some("Item 0")).unwrap();
    assert_eq!((first.created_by.as_str(), first.author.as_str()), ("asha", "asha"));
}

#[test]
fn removal_archive_currency_and_notes_through_the_api() {
    use dac::ledger::ActivityKind;
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    let gid = asha.create_group("Flat".into(), "asha".into(), "eur".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    assert_eq!(bala.groups().unwrap()[0].currency, "EUR", "the invite carries the currency");
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    asha.add_expense(gid.clone(), Some("Rent".into()), vec![share("asha", 1000)], vec![share("asha", 500), share("bala", 500)]).unwrap();
    let n = bala.add_note(gid.clone(), "Landlord visits Friday".into());
    assert!(n.is_err(), "not a member on bala's phone until synced");
    sync(&bala, &asha, &gid);
    let n = bala.add_note(gid.clone(), "Landlord visits Friday".into()).unwrap();
    sync(&bala, &asha, &gid);
    let d = asha.detail(gid.clone()).unwrap();
    assert_eq!((d.notes.len(), d.notes[0].author.as_str(), d.notes[0].mine), (1, "bala", false));
    assert!(asha.delete_note(gid.clone(), n.clone()).is_err(), "only the author");

    assert!(bala.remove_member(gid.clone(), "asha".into()).is_err(), "only the creator");
    asha.remove_member(gid.clone(), "bala".into()).unwrap();
    sync(&bala, &asha, &gid);
    let bd = bala.detail(gid.clone()).unwrap();
    assert!(bd.summary.removed && !bd.summary.is_member);
    assert!(bala.add_expense(gid.clone(), None, vec![share("bala", 10)], vec![share("asha", 10)]).is_err());
    let ad = asha.detail(gid.clone()).unwrap();
    assert!(ad.members.iter().any(|m| m.name == "bala" && m.removed && m.net == -500), "the debt stays");
    assert!(ad.activity.iter().any(|a| matches!(a.kind, ActivityKind::Removed)));
    asha.add_payment(gid.clone(), "bala".into(), "asha".into(), 500, None).unwrap();
    assert_eq!(asha.detail(gid.clone()).unwrap().me.net, 0, "and can be settled");

    asha.set_archived(gid.clone(), true).unwrap();
    assert!(asha.groups().unwrap()[0].archived);
    assert!(asha.groups().unwrap()[0].bytes > 0);
    assert!(asha.set_currency(gid.clone(), "rupees".into()).is_err());
}

#[test]
fn solo_group_with_ghosts_then_a_ghost_is_handed_to_a_friend_who_joins() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    // a solo group: asha alone, with two friends who don't have the app
    let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    asha.add_ghost(gid.clone(), "Raj".into()).unwrap();
    asha.add_ghost(gid.clone(), "Sam".into()).unwrap();
    assert!(asha.add_ghost(gid.clone(), "Raj".into()).is_err(), "names are unique");
    assert!(asha.add_ghost(gid.clone(), "asha".into()).is_err());
    asha.add_expense(gid.clone(), Some("Villa".into()), vec![share("Raj", 900)], vec![share("Raj", 300), share("Sam", 300), share("asha", 300)]).unwrap();
    let d = asha.detail(gid.clone()).unwrap();
    assert_eq!(d.summary.members, 3, "ghosts count as people");
    assert!(d.members.iter().any(|m| m.name == "Raj" && m.ghost && m.net == 600));
    assert!(d.peers.iter().all(|p| p.name == "asha"), "ghosts have no phone to sync with");
    assert!(d.activity.iter().any(|a| matches!(a.kind, ActivityKind::Ghost)));

    // later Raj installs the app and joins as "Rajesh"; asha hands the ghost to him
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "Rajesh".into()).unwrap();
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    assert!(bala.assign_ghost(gid.clone(), "Raj".into(), "Rajesh".into()).is_err(), "only the creator");
    asha.assign_ghost(gid.clone(), "Raj".into(), "Rajesh".into()).unwrap();
    sync(&bala, &asha, &gid);
    let d = bala.detail(gid.clone()).unwrap();
    assert_eq!(d.me.net, 600, "Raj's money is Rajesh's now");
    assert!(d.members.iter().all(|m| m.name != "Raj"));
    assert!(d.me.owed_to_me.iter().any(|p| p.name == "Sam" && p.amount == 300), "pairs fold too");
    assert!(d.activity.iter().any(|a| a.paid_by.iter().any(|s| s.name == "Rajesh") && a.note.as_deref() == Some("Villa")));
    // Rajesh can now edit what Raj was in; nobody can charge "Raj" anew
    let villa = d.activity.iter().find(|a| a.note.as_deref() == Some("Villa")).unwrap().obj.clone();
    bala.delete_item(gid.clone(), villa).unwrap();
    assert!(asha.add_expense(gid.clone(), None, vec![share("Raj", 10)], vec![share("asha", 10)]).is_err());
    assert_eq!(net(&bala, &gid, "Rajesh"), 0);
}

#[test]
fn a_friend_joining_under_a_ghosts_name_becomes_that_ghost() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, sam) = (mem(), mem());
    let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    asha.add_ghost(gid.clone(), "Sam".into()).unwrap();
    asha.add_expense(gid.clone(), Some("Cab".into()), vec![share("Sam", 600)], vec![share("Sam", 300), share("asha", 300)]).unwrap();
    // Sam installs the app and joins as "Sam": his phone sends a join request in its Hello
    sam.join_group(asha.invite_code(gid.clone()).unwrap(), "Sam".into()).unwrap();
    sync(&sam, &asha, &gid);
    let jr = asha.detail(gid.clone()).unwrap().join_requests;
    assert!(jr.len() == 1 && jr[0].is_ghost, "the creator is told this is the Sam they've been keeping");
    asha.approve_join(gid.clone(), jr[0].key.clone()).unwrap();
    sync(&sam, &asha, &gid);
    let d = sam.detail(gid.clone()).unwrap();
    assert!(d.summary.is_member);
    assert_eq!(d.me.net, 300, "Sam's phone shows what Sam is owed, as Sam");
    assert!(d.members.iter().all(|m| !m.ghost), "Sam isn't a ghost any more");
    assert!(d.peers.iter().any(|p| p.name == "Sam"), "and has a phone to sync with");
    assert!(d.me.owed_to_me.iter().any(|p| p.name == "asha" && p.amount == 300));
    let cab = d.activity.iter().find(|a| a.note.as_deref() == Some("Cab")).unwrap();
    assert!(cab.handed.is_empty(), "nothing was handed: it was always Sam");
}

#[test]
fn an_itemised_expense_syncs_with_its_items_and_edits_like_any_other() {
    let dir = tempfile::tempdir().unwrap();
    let path = |n: &str| dir.path().join(n).to_string_lossy().to_string();
    let asha = Arc::new(Ledger::open(path("asha.db")).unwrap());
    let bala = Arc::new(Ledger::open(path("bala.db")).unwrap());
    let gid = asha.create_group("Lunch".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    sync(&bala, &asha, &gid);
    let key = asha.detail(gid.clone()).unwrap().join_requests[0].key.clone();
    asha.approve_join(gid.clone(), key).unwrap();

    let item = |label: &str, shares: &[(&str, i64)]| SubItem { label: label.into(), owed_by: shares.iter().map(|(n, a)| share(n, *a)).collect() };
    let items = vec![
        item("  Paneer tikka ", &[("asha", 30000), ("bala", 30000)]),
        item("Lassi", &[("asha", 20000)]),
        item("Tip", &[("bala", 10000)]),
    ];
    let paid = vec![share("asha", 90000)];
    // Paid must match the items; labels must be there; amounts positive.
    assert!(asha.add_itemised_expense(gid.clone(), None, vec![share("asha", 80000)], items.clone()).is_err());
    assert!(asha.add_itemised_expense(gid.clone(), None, paid.clone(), vec![]).is_err());
    assert!(asha.add_itemised_expense(gid.clone(), None, paid.clone(), vec![item(" ", &[("asha", 90000)])]).is_err());
    assert!(asha.add_itemised_expense(gid.clone(), None, paid.clone(), vec![item("x", &[("asha", 0)])]).is_err());
    let obj = asha.add_itemised_expense(gid.clone(), Some("Lunch".into()), paid, items).unwrap();

    sync(&asha, &bala, &gid);
    assert_eq!(net(&bala, &gid, "bala"), -40000, "30000 of the paneer + the 10000 tip");
    let act = bala.detail(gid.clone()).unwrap().activity;
    let lunch = act.iter().find(|a| a.obj == obj).unwrap();
    assert_eq!(lunch.items.iter().map(|i| i.label.as_str()).collect::<Vec<_>>(), ["Paneer tikka", "Lassi", "Tip"]);
    assert_eq!(lunch.owed_by, vec![share("asha", 50000), share("bala", 40000)]);
    assert_eq!(lunch.items[0].owed_by, vec![share("asha", 30000), share("bala", 30000)]);

    // bala re-itemises it; then a plain edit drops the items.
    bala.edit_itemised_expense(gid.clone(), obj.clone(), Some("Lunch".into()), vec![share("asha", 90000)], vec![item("Thali", &[("asha", 45000), ("bala", 45000)])])
        .unwrap();
    sync(&bala, &asha, &gid);
    assert_eq!(net(&asha, &gid, "bala"), -45000);
    let hist = asha.history(gid.clone(), obj.clone()).unwrap();
    assert_eq!((hist.len(), hist[0].items.len() + hist[1].items.len()), (2, 4));
    asha.edit_expense(gid.clone(), obj.clone(), None, vec![share("asha", 90000)], vec![share("bala", 90000)]).unwrap();
    let lunch = asha.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == obj).unwrap();
    assert!(lunch.items.is_empty() && lunch.edited);
}

/// An entry goes to another phone whole, in one frame. One too big for that could never leave,
/// and everything written after it would be stuck behind it, so it's refused when it's made.
#[test]
fn a_bill_too_big_to_sync_is_refused_when_it_is_made() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala) = (mem(), mem());
    let gid = asha.create_group("Offsite".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
    let people: Vec<String> = (0..60).map(|i| format!("Colleague {i:02}")).collect();
    for n in &people {
        asha.add_ghost(gid.clone(), n.clone()).unwrap();
    }
    let dinner = |lines: usize| {
        let items = (0..lines).map(|i| SubItem { label: format!("Dish number {i}"), owed_by: people.iter().map(|n| share(n, 2500)).collect() }).collect();
        asha.add_itemised_expense(gid.clone(), Some("Dinner".into()), vec![share("asha", (lines * people.len()) as i64 * 2500)], items)
    };
    let most = (1..=100).rev().find(|n| dinner(*n).is_ok()).expect("a bill it takes");
    assert!((40..100).contains(&most), "{most}");
    let why = dinner(100).unwrap_err().to_string();
    assert!(why.contains("too much for one expense"), "{why}");
    // the biggest one it took reaches the others, and so does what comes after it
    asha.add_expense(gid.clone(), Some("Taxi".into()), vec![share("asha", 100)], vec![share("bala", 100)]).unwrap();
    sync(&asha, &bala, &gid);
    assert_eq!(net(&bala, &gid, "bala"), -100);
}

#[test]
fn groups_list_recent_first_with_pins_on_top() {
    let dir = tempfile::tempdir().unwrap();
    let path = |n: &str| dir.path().join(n).to_string_lossy().to_string();
    let l = Ledger::open(path("a.db")).unwrap();
    let ids: Vec<String> = ["One", "Two", "Three", "Four", "Five"]
        .iter()
        .map(|n| {
            let id = l.create_group((*n).into(), "me".into(), "INR".into()).unwrap();
            std::thread::sleep(std::time::Duration::from_millis(3));
            id
        })
        .collect();
    let order = |l: &Ledger| l.groups().unwrap().iter().map(|g| g.name.clone()).collect::<Vec<_>>();
    assert_eq!(order(&l), ["Five", "Four", "Three", "Two", "One"], "newest first");

    // activity in an old group brings it up
    l.add_expense(ids[0].clone(), None, vec![share("me", 100)], vec![share("me", 100)]).unwrap();
    assert_eq!(order(&l)[0], "One");

    // pins go on top, at most three, and survive a reopen
    l.set_pinned(ids[1].clone(), true).unwrap();
    assert_eq!(order(&l)[0], "Two");
    l.set_pinned(ids[1].clone(), true).unwrap(); // pinning twice is harmless
    l.set_pinned(ids[2].clone(), true).unwrap();
    l.set_pinned(ids[3].clone(), true).unwrap();
    let e = l.set_pinned(ids[4].clone(), true).unwrap_err().to_string();
    assert!(e.contains("up to 3"), "{e}");
    assert_eq!(order(&l)[..3], ["Four", "Three", "Two"], "pinned, most recently active first");
    drop(l);
    let l = Ledger::open(path("a.db")).unwrap();
    assert_eq!(l.groups().unwrap().iter().filter(|g| g.pinned).count(), 3);

    // archiving unpins (and frees a place); an archived group can't be pinned
    l.set_archived(ids[3].clone(), true).unwrap();
    let four = l.groups().unwrap().into_iter().find(|g| g.id == ids[3]).unwrap();
    assert!(four.archived && !four.pinned);
    assert!(l.set_pinned(ids[3].clone(), true).is_err());
    l.set_pinned(ids[4].clone(), true).unwrap();
    l.set_archived(ids[3].clone(), false).unwrap();
    assert!(!l.groups().unwrap().into_iter().find(|g| g.id == ids[3]).unwrap().pinned, "restoring doesn't re-pin");

    // unpinning drops it back into the recency order
    l.set_pinned(ids[1].clone(), false).unwrap();
    let names = order(&l);
    assert_eq!(names[..2], ["Five", "Three"]);
    assert!(names.iter().position(|n| n == "Two").unwrap() > names.iter().position(|n| n == "One").unwrap());
    assert!(l.set_pinned("nope".into(), true).is_err());
}

#[test]
fn an_expense_date_is_a_label_that_syncs_and_survives_edits() {
    let dir = tempfile::tempdir().unwrap();
    let path = |n: &str| dir.path().join(n).to_string_lossy().to_string();
    let asha = Arc::new(Ledger::open(path("asha.db")).unwrap());
    let bala = Arc::new(Ledger::open(path("bala.db")).unwrap());
    let gid = asha.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    sync(&bala, &asha, &gid);
    let key = asha.detail(gid.clone()).unwrap().join_requests[0].key.clone();
    asha.approve_join(gid.clone(), key).unwrap();

    let paid = vec![share("asha", 1000)];
    let owed = vec![share("asha", 500), share("bala", 500)];
    let save = |obj: Option<String>, date: &str| asha.save_expense(gid.clone(), obj, Some("Fuel".into()), paid.clone(), owed.clone(), vec![], Some(date.into()));
    for bad in ["2025-02-30", "yesterday", "1999-12-31", "2999-01-01"] {
        assert!(save(None, bad).is_err(), "{bad}");
    }
    let obj = save(None, " 2025-12-01 ").unwrap();
    let before = net(&asha, &gid, "bala");
    sync(&asha, &bala, &gid);
    let a = bala.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == obj).unwrap();
    assert_eq!(a.date.as_deref(), Some("2025-12-01"), "trimmed, and synced");
    assert!(a.created_ms > 1_764_547_200_000, "the real time it was added is kept alongside");
    assert_eq!(net(&bala, &gid, "bala"), before, "the date changes no balance");

    // an edit carries the date it's given; a blank date clears it; the history keeps each one
    asha.save_expense(gid.clone(), Some(obj.clone()), None, paid.clone(), owed.clone(), vec![], Some("2025-11-30".into())).unwrap();
    asha.save_expense(gid.clone(), Some(obj.clone()), None, paid.clone(), owed.clone(), vec![], Some("  ".into())).unwrap();
    let a = asha.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == obj).unwrap();
    assert_eq!(a.date, None);
    let hist = asha.history(gid.clone(), obj.clone()).unwrap();
    let dates: Vec<_> = hist.iter().map(|h| h.date.clone()).collect();
    assert!(dates.contains(&Some("2025-12-01".into())) && dates.contains(&Some("2025-11-30".into())) && dates.contains(&None));

    // itemised and dated together
    let sub = SubItem { label: "Diesel".into(), owed_by: owed.clone() };
    let o2 = asha.save_expense(gid.clone(), None, None, paid.clone(), vec![], vec![sub], Some("2025-12-02".into())).unwrap();
    let a = asha.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == o2).unwrap();
    assert_eq!((a.items.len(), a.date.as_deref()), (1, Some("2025-12-02")));
}

#[test]
fn one_shared_cloud_file_keeps_far_apart_phones_in_sync_even_when_writes_collide() {
    // The cloud plugin's loop on every phone: read the file, import it, write ours back
    // unless the file already holds exactly what we do (and our receipt for it).
    fn round(l: &Ledger, gid: &str, file: &mut Vec<u8>) {
        if !file.is_empty() {
            let s = l.import_cloud(file.clone()).unwrap();
            if s.same {
                return;
            }
        }
        *file = l.export_cloud(gid.into()).unwrap();
    }
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala, chirag) = (mem(), mem(), mem());
    let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    let mut cloud = Vec::new();
    round(&asha, &gid, &mut cloud); // asha creates the file

    // bala joins from a pasted invite; the join request reaches asha through the file.
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    round(&bala, &gid, &mut cloud);
    round(&asha, &gid, &mut cloud);
    let req = asha.detail(gid.clone()).unwrap().join_requests;
    assert_eq!(req.len(), 1);
    asha.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    chirag.join_group(asha.invite_code(gid.clone()).unwrap(), "chirag".into()).unwrap();
    round(&chirag, &gid, &mut cloud);
    round(&asha, &gid, &mut cloud);
    let req = asha.detail(gid.clone()).unwrap().join_requests;
    asha.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    round(&asha, &gid, &mut cloud);
    round(&bala, &gid, &mut cloud);
    round(&chirag, &gid, &mut cloud);
    assert!(bala.groups().unwrap()[0].is_member && chirag.groups().unwrap()[0].is_member);
    assert_eq!(bala.detail(gid.clone()).unwrap().syncs[0].via, "cloud");

    // bala and chirag both read the same file, then both write: chirag's write wins, bala's
    // expense is missing from the file for a while...
    bala.add_expense(gid.clone(), Some("Dinner".into()), vec![share("bala", 900)], vec![share("asha", 300), share("bala", 300), share("chirag", 300)]).unwrap();
    chirag.add_expense(gid.clone(), Some("Cab".into()), vec![share("chirag", 600)], vec![share("asha", 200), share("bala", 200), share("chirag", 200)]).unwrap();
    let before = cloud.clone();
    let mut b_copy = before.clone();
    round(&bala, &gid, &mut b_copy);
    let mut c_copy = before;
    round(&chirag, &gid, &mut c_copy);
    cloud = c_copy; // last writer wins
    round(&asha, &gid, &mut cloud);
    assert_eq!(asha.detail(gid.clone()).unwrap().me.net, -200, "asha has chirag's cab only so far");

    // ...until bala's next round puts it back. Nothing is lost.
    round(&bala, &gid, &mut cloud);
    round(&asha, &gid, &mut cloud);
    round(&chirag, &gid, &mut cloud);
    for l in [&asha, &bala, &chirag] {
        round(l, &gid, &mut cloud);
    }
    let nets: Vec<i64> = [&asha, &bala, &chirag].iter().map(|l| l.detail(gid.clone()).unwrap().me.net).collect();
    assert_eq!(nets, vec![-500, 400, 100]);
    // and every phone knows the others have it all, whoever wrote the file last
    for l in [&asha, &bala, &chirag] {
        let d = l.detail(gid.clone()).unwrap();
        assert!(d.peers.iter().all(|p| matches!(p.status, SyncStatus::Me | SyncStatus::InSync)), "{:?}", d.peers);
    }

    // Settled: every phone reads the file and finds nothing to write.
    for l in [&asha, &bala, &chirag] {
        assert!(l.import_cloud(cloud.clone()).unwrap().same);
    }
    // Reading back your own write isn't logged as a sync with anyone.
    let mine = asha.export_cloud(gid.clone()).unwrap();
    let n = asha.detail(gid.clone()).unwrap().syncs.len();
    asha.import_cloud(mine).unwrap();
    assert_eq!(asha.detail(gid.clone()).unwrap().syncs.len(), n);
}

/// Someone who can't be let in because their name is taken can delete the group and come back
/// under another one; somebody who was let in always comes back as themself.
#[test]
fn a_taken_name_can_be_changed_by_joining_again() {
    let dir = tempfile::tempdir().unwrap();
    let open = |n: &str| Ledger::open(dir.path().join(n).to_string_lossy().to_string()).unwrap();
    let (a, b) = (open("a.db"), open("b.db"));
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    a.add_ghost(gid.clone(), "Raj".into()).unwrap();
    let invite = a.invite_code(gid.clone()).unwrap();
    assert!(b.join_group(invite.clone(), "asha".into()).is_err(), "the creator's name, whatever its capitals");

    b.join_group(invite.clone(), "raj".into()).unwrap();
    let no = a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap_err().to_string();
    assert!(no.contains("\"Raj\""), "{no}");
    b.leave_group(gid.clone()).unwrap();
    b.join_group(invite.clone(), "Raju".into()).unwrap();
    assert_eq!(a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap(), "Raju");
    b.import_updates(a.export_updates(gid.clone()).unwrap()).unwrap();
    assert!(b.groups().unwrap()[0].is_member);

    // let in by now: whatever they type next time, they're Raju
    b.leave_group(gid.clone()).unwrap();
    b.join_group(invite, "Someone".into()).unwrap();
    assert_eq!(b.groups().unwrap()[0].my_name, "Raju");
}

/// Two people each delete the same expense before their phones have met: it's deleted, and
/// the list says so, as the balances do.
#[test]
fn deleted_on_two_phones_at_once_is_deleted() {
    let dir = tempfile::tempdir().unwrap();
    let open = |n: &str| Ledger::open(dir.path().join(n).to_string_lossy().to_string()).unwrap();
    let (a, b) = (open("a.db"), open("b.db"));
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    b.join_group(a.invite_code(gid.clone()).unwrap(), "Bala".into()).unwrap();
    a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
    let cab = a.add_expense(gid.clone(), Some("Cab".into()), vec![share("Asha", 1000)], vec![share("Asha", 500), share("Bala", 500)]).unwrap();
    let paid = a.add_payment(gid.clone(), "Asha".into(), "Bala".into(), 300, None).unwrap();
    sync(&a, &b, &gid);
    for l in [&a, &b] {
        l.delete_item(gid.clone(), cab.clone()).unwrap();
        l.delete_item(gid.clone(), paid.clone()).unwrap();
    }
    sync(&a, &b, &gid);
    for l in [&a, &b] {
        let d = l.detail(gid.clone()).unwrap();
        assert_eq!(d.summary.my_net, 0);
        for obj in [&cab, &paid] {
            let it = d.activity.iter().find(|x| x.obj == *obj).unwrap();
            assert!(it.voided && !it.conflicted, "{:?} still looks live", it.kind);
            assert_eq!(it.my_delta, 0, "and it counts for nothing");
        }
        assert!(l.photo_objects(gid.clone()).unwrap().is_empty(), "its bill photos aren't passed on either");
    }
}

/// Someone the creator removed can ask to come back, as a new person: their old key stays
/// removed for good, so with it they could never be let in again.
#[test]
fn someone_removed_can_ask_to_come_back() {
    let dir = tempfile::tempdir().unwrap();
    let open = |n: &str| Ledger::open(dir.path().join(n).to_string_lossy().to_string()).unwrap();
    let (a, b) = (open("a.db"), open("b.db"));
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    let invite = a.invite_code(gid.clone()).unwrap();
    b.join_group(invite.clone(), "Bala".into()).unwrap();
    a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
    a.remove_member(gid.clone(), "Bala".into()).unwrap();
    sync(&a, &b, &gid);
    assert!(b.groups().unwrap()[0].removed);

    b.leave_group(gid.clone()).unwrap();
    b.join_group(invite.clone(), "Bala K".into()).unwrap();
    sync(&b, &a, &gid);
    let req = a.detail(gid.clone()).unwrap().join_requests;
    assert_eq!(req.iter().map(|r| r.name.as_str()).collect::<Vec<_>>(), ["Bala K"]);
    a.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    sync(&a, &b, &gid);
    let g = b.groups().unwrap().remove(0);
    assert!(g.is_member && !g.removed && g.my_name == "Bala K");
}

/// A member card or join request whose key isn't a key is turned away, never acted on.
#[test]
fn a_card_with_a_made_up_key_is_refused() {
    use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
    let dir = tempfile::tempdir().unwrap();
    let a = Ledger::open(dir.path().join("a.db").to_string_lossy().to_string()).unwrap();
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    // 64 bytes, as a real one has, but with a letter lying across the 16th
    let key = format!("{}é{}", "a".repeat(15), "b".repeat(47));
    let card = std::collections::BTreeMap::from([("group", gid.clone()), ("name", "Bala".to_string()), ("key", key)]);
    let code = format!("DACM1:{}", URL_SAFE_NO_PAD.encode(serde_ipld_dagcbor::to_vec(&card).unwrap()));
    assert!(a.accept_member_card(code).is_err());
    assert_eq!(a.detail(gid).unwrap().members.len(), 1);
}

#[test]
fn edit_delete_and_pay_are_offered_only_where_the_ledger_takes_them() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (asha, bala, chirag) = (mem(), mem(), mem());
    let gid = asha.create_group("Flat".into(), "asha".into(), "INR".into()).unwrap();
    for (l, n) in [(&bala, "bala"), (&chirag, "chirag")] {
        l.join_group(asha.invite_code(gid.clone()).unwrap(), n.into()).unwrap();
        asha.accept_member_card(l.member_card(gid.clone()).unwrap()).unwrap();
    }
    asha.add_ghost(gid.clone(), "Raj".into()).unwrap();
    sync(&bala, &asha, &gid);
    sync(&chirag, &asha, &gid);
    let dinner = asha.add_expense(gid.clone(), Some("Dinner".into()), vec![share("asha", 600)], vec![share("asha", 300), share("bala", 300)]).unwrap();
    let villa = asha.add_expense(gid.clone(), Some("Villa".into()), vec![share("Raj", 500)], vec![share("Raj", 250), share("chirag", 250)]).unwrap();
    sync(&bala, &asha, &gid);
    let paid = bala.add_payment(gid.clone(), "bala".into(), "asha".into(), 300, None).unwrap();
    sync(&bala, &asha, &gid);
    sync(&chirag, &asha, &gid);
    let entries = |l: &Ledger| l.detail(gid.clone()).unwrap().activity.len();
    let before = entries(&chirag);

    // an expense: whoever it names, or acts for someone it names (the creator, for a ghost)
    assert!(asha.can_change(gid.clone(), dinner.clone()).unwrap());
    assert!(bala.can_change(gid.clone(), dinner.clone()).unwrap());
    assert!(!chirag.can_change(gid.clone(), dinner.clone()).unwrap());
    assert!(asha.can_change(gid.clone(), villa.clone()).unwrap(), "the creator acts for Raj");
    assert!(chirag.can_change(gid.clone(), villa.clone()).unwrap());
    assert!(!bala.can_change(gid.clone(), villa.clone()).unwrap());
    // a payment: either of the two
    assert!(bala.can_change(gid.clone(), paid.clone()).unwrap());
    assert!(asha.can_change(gid.clone(), paid.clone()).unwrap());
    assert!(!chirag.can_change(gid.clone(), paid.clone()).unwrap());
    assert!(!chirag.can_change(gid.clone(), "nothing".into()).unwrap());
    // recording one: either of the two, or whoever acts for them
    assert!(chirag.can_pay(gid.clone(), "chirag".into(), "asha".into()).unwrap());
    assert!(chirag.can_pay(gid.clone(), "bala".into(), "chirag".into()).unwrap());
    assert!(!chirag.can_pay(gid.clone(), "bala".into(), "asha".into()).unwrap());
    assert!(asha.can_pay(gid.clone(), "Raj".into(), "chirag".into()).unwrap());
    assert!(!bala.can_pay(gid.clone(), "Raj".into(), "chirag".into()).unwrap());
    assert!(!asha.can_pay(gid.clone(), "asha".into(), "asha".into()).unwrap());
    assert_eq!(entries(&chirag), before, "asking stores nothing");

    // and each answer is what the ledger then does
    assert!(chirag.delete_item(gid.clone(), dinner.clone()).is_err());
    assert!(chirag.edit_payment(gid.clone(), paid.clone(), 200, None).is_err());
    assert!(chirag.add_payment(gid.clone(), "bala".into(), "asha".into(), 100, None).is_err());
    assert!(bala.add_payment(gid.clone(), "Raj".into(), "chirag".into(), 100, None).is_err());
    asha.add_payment(gid.clone(), "Raj".into(), "chirag".into(), 100, None).unwrap();
    chirag.delete_item(gid.clone(), villa.clone()).unwrap();
    bala.delete_item(gid.clone(), dinner).unwrap();
    assert!(!chirag.can_change(gid.clone(), paid).unwrap());
}

/// A phone waiting to be let in asks again at every sync, so a request the creator has turned
/// down must stay turned down: it was back on the screen seconds later. Their code still lets them in.
#[test]
fn a_dismissed_request_does_not_come_back() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (a, b) = (mem(), mem());
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    b.join_group(a.invite_code(gid.clone()).unwrap(), "Bala".into()).unwrap();
    sync(&b, &a, &gid);
    let req = a.detail(gid.clone()).unwrap().join_requests;
    assert_eq!((req.len(), a.groups().unwrap()[0].pending_joins), (1, 1));

    a.dismiss_join(gid.clone(), req[0].key.clone()).unwrap();
    sync(&b, &a, &gid);
    a.import_updates(b.export_updates(gid.clone()).unwrap()).unwrap();
    assert!(a.detail(gid.clone()).unwrap().join_requests.is_empty(), "asked again, and still dismissed");
    assert_eq!(a.groups().unwrap()[0].pending_joins, 0);

    a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
    sync(&a, &b, &gid);
    assert!(b.groups().unwrap()[0].is_member);
}

/// A newcomer who picked a name somebody in the group already has isn't that person. Nobody can
/// let them in under it, and until they pick another nothing of the other's is shown as theirs.
#[test]
fn a_newcomer_with_a_members_name_is_not_that_member() {
    let mem = || Ledger::open(":memory:".into()).unwrap();
    let (a, b, c) = (mem(), mem(), mem());
    let gid = a.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    let invite = a.invite_code(gid.clone()).unwrap();
    b.join_group(invite.clone(), "Bala".into()).unwrap();
    a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
    a.add_expense(gid.clone(), Some("Cab".into()), vec![share("Asha", 1000)], vec![share("Asha", 500), share("Bala", 500)]).unwrap();
    sync(&a, &b, &gid);
    b.add_note(gid.clone(), "Keys are with me".into()).unwrap();
    sync(&b, &a, &gid);

    c.join_group(invite.clone(), "Bala".into()).unwrap();
    sync(&c, &a, &gid);
    let d = c.detail(gid.clone()).unwrap();
    assert!(!d.summary.is_member);
    assert_eq!(d.summary.name_taken.as_deref(), Some("Bala"));
    assert_eq!(d.summary.my_net, 0, "that's what the other Bala owes");
    assert_eq!((d.me.net, d.me.share, d.me.i_owe.len()), (0, 0, 0));
    assert!(d.members.iter().all(|m| !m.is_me) && d.members.len() == 2);
    assert!(d.activity.iter().all(|x| x.my_delta == 0) && d.notes.iter().all(|n| !n.mine));
    assert!(d.peers.iter().any(|p| p.name == "Bala"), "the other Bala is a phone like any other");
    // the real one still sees their own
    let real = b.detail(gid.clone()).unwrap().summary;
    assert_eq!((real.my_net, real.name_taken), (-500, None));

    // Someone without the app is different: whoever joins with exactly their name becomes them.
    // And whatever the newcomer's phone says, the creator's does too when asked to let them in.
    let joins = |name: &str| {
        let l = mem();
        l.join_group(invite.clone(), name.into()).unwrap();
        sync(&l, &a, &gid);
        let taken = l.groups().unwrap()[0].name_taken.clone();
        (taken, l.member_card(gid.clone()).unwrap())
    };
    a.add_ghost(gid.clone(), "Raj".into()).unwrap();
    assert_eq!(joins("Raj").0, None);
    let (taken, card) = joins("raj");
    assert_eq!(taken.as_deref(), Some("Raj"));
    assert!(a.accept_member_card(card).unwrap_err().to_string().contains("as \"Raj\" to take that over"));
    a.assign_ghost(gid.clone(), "Raj".into(), "Bala".into()).unwrap();
    for name in ["Raj", "raj"] {
        let (taken, card) = joins(name);
        assert_eq!(taken.as_deref(), Some("Raj"), "handed over: it's Bala's now");
        assert!(a.accept_member_card(card).unwrap_err().to_string().contains("handed to Bala"));
    }
}

/// Three debts round in a circle cancel out: everyone is even, so nobody is asked to pay, and
/// the circle doesn't come back with the next expense.
#[test]
fn once_everyone_is_even_nobody_is_asked_to_pay() {
    let l = Ledger::open(":memory:".into()).unwrap();
    let gid = l.create_group("Trip".into(), "Asha".into(), "INR".into()).unwrap();
    l.add_ghost(gid.clone(), "Bala".into()).unwrap();
    l.add_ghost(gid.clone(), "Chitra".into()).unwrap();
    let pay = |who: &str, of: &str, amount: i64| {
        // (two in the same millisecond have no first and second)
        std::thread::sleep(std::time::Duration::from_millis(3));
        l.add_expense(gid.clone(), Some("Tea".into()), vec![share(who, amount)], vec![share(of, amount)]).unwrap()
    };
    let owed = |who: &str| {
        let p = l.ledger(gid.clone(), who.into()).unwrap();
        assert_eq!(p.owed_to_me.iter().map(|x| x.amount).sum::<i64>() - p.i_owe.iter().map(|x| x.amount).sum::<i64>(), p.net, "{who}'s add up");
        p.owed_to_me.iter().map(|x| (x.name.clone(), x.amount)).collect::<Vec<_>>()
    };
    pay("Asha", "Bala", 100);
    pay("Bala", "Chitra", 100);
    assert_eq!(owed("Bala"), [("Chitra".to_string(), 100)], "still open while anyone is out");
    let last = pay("Chitra", "Asha", 100);
    assert!(["Asha", "Bala", "Chitra"].iter().all(|n| owed(n).is_empty()));
    pay("Asha", "Bala", 90);
    assert_eq!(owed("Asha"), [("Bala".to_string(), 90)]);
    assert!(owed("Bala").is_empty() && owed("Chitra").is_empty());
    // take one side of the circle away, and the rest of it is owed again
    l.delete_item(gid.clone(), last).unwrap();
    assert_eq!((owed("Asha"), owed("Bala")), (vec![("Bala".to_string(), 190)], vec![("Chitra".to_string(), 100)]));
}

//! Payment ids people share with their group: they reach everyone, by every way of syncing, and
//! nobody but their owner can set, change or bring back one.

use dac::{Ledger, SyncSession};
use std::sync::Arc;

fn mem() -> Arc<Ledger> {
    Ledger::open(":memory:".into()).unwrap()
}

fn sync(a: &Arc<Ledger>, b: &Arc<Ledger>, gid: &str) {
    let x: Arc<SyncSession> = a.clone().sync_initiator(gid.into()).unwrap();
    let y = b.clone().sync_responder();
    let (mut to_y, mut to_x) = (x.start().unwrap(), y.start().unwrap());
    while !(x.is_done() && y.is_done()) {
        assert!(!to_x.is_empty() || !to_y.is_empty(), "sync stalled");
        for f in std::mem::take(&mut to_y) {
            assert!(f.len() <= 65535);
            to_x.extend(y.on_frame(f).unwrap());
        }
        for f in std::mem::take(&mut to_x) {
            to_y.extend(x.on_frame(f).unwrap());
        }
    }
}

/// "name=id name=id", as [l] knows them.
fn ids(l: &Ledger, gid: &str) -> String {
    l.pay_ids(gid.into()).unwrap().iter().map(|p| format!("{}={}", p.name, p.id)).collect::<Vec<_>>().join(" ")
}

/// asha made the group; the others are in it.
fn group(others: &[&str]) -> (String, Vec<Arc<Ledger>>) {
    let asha = mem();
    let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    let mut all = vec![asha.clone()];
    for n in others {
        let l = mem();
        l.join_group(asha.invite_code(gid.clone()).unwrap(), n.to_string()).unwrap();
        asha.accept_member_card(l.member_card(gid.clone()).unwrap()).unwrap();
        all.push(l);
    }
    for l in &all[1..] {
        sync(&asha, l, &gid);
    }
    (gid, all)
}

#[test]
fn a_shared_id_reaches_everyone_changes_and_can_be_taken_back() {
    let (gid, p) = group(&["bala", "chen"]);
    let (asha, bala, chen) = (&p[0], &p[1], &p[2]);
    let before = asha.detail(gid.clone()).unwrap().activity.len();
    assert!(!bala.set_pay_id(gid.clone(), "".into()).unwrap(), "nothing shared, nothing to take back");
    assert!(bala.set_pay_id(gid.clone(), " bala@okbank ".into()).unwrap());
    assert!(!bala.set_pay_id(gid.clone(), "bala@okbank".into()).unwrap(), "the same again is no change");
    assert!(bala.set_pay_id(gid.clone(), "two words".into()).is_err());
    sync(bala, asha, &gid);
    assert_eq!(ids(asha, &gid), "bala=bala@okbank");
    // chen never meets bala: asha's phone passes it on
    sync(chen, asha, &gid);
    assert_eq!(ids(chen, &gid), "bala=bala@okbank");

    bala.set_pay_id(gid.clone(), "bala@new".into()).unwrap();
    sync(asha, bala, &gid);
    assert_eq!(ids(asha, &gid), "bala=bala@new");
    // chen still has the old one, which mustn't come back over the new one
    sync(chen, asha, &gid);
    assert_eq!((ids(asha, &gid), ids(chen, &gid)), ("bala=bala@new".into(), "bala=bala@new".into()));

    bala.set_pay_id(gid.clone(), "".into()).unwrap();
    sync(asha, bala, &gid);
    sync(chen, asha, &gid);
    sync(chen, bala, &gid);
    assert_eq!([ids(asha, &gid), ids(bala, &gid), ids(chen, &gid)], ["", "", ""], "taken back everywhere");
    // it was never part of the history
    assert_eq!(asha.detail(gid).unwrap().activity.len(), before);
}

#[test]
fn files_and_codes_carry_it_too_and_a_cloud_file_settles() {
    let (gid, p) = group(&["bala", "chen"]);
    let (asha, bala, chen) = (&p[0], &p[1], &p[2]);
    bala.set_pay_id(gid.clone(), "bala@okbank".into()).unwrap();
    asha.import_updates_text(bala.export_updates_text(gid.clone()).unwrap()).unwrap();
    assert_eq!(ids(asha, &gid), "bala=bala@okbank");

    // a cloud file everyone is up to date with; then asha shares hers
    let mut file = asha.export_cloud(gid.clone()).unwrap();
    for l in [bala, chen] {
        l.import_cloud(file).unwrap();
        file = l.export_cloud(gid.clone()).unwrap();
    }
    assert!(asha.import_cloud(file.clone()).unwrap().same);
    asha.set_pay_id(gid.clone(), "asha@okbank".into()).unwrap();
    assert!(!asha.import_cloud(file).unwrap().same, "it isn't in the file yet: to be written");
    let file = asha.export_cloud(gid.clone()).unwrap();
    let s = chen.import_cloud(file.clone()).unwrap();
    assert!(s.received == 0 && s.seen > 0, "news for the screen, though no entry came in");
    assert_eq!(ids(chen, &gid), "asha=asha@okbank bala=bala@okbank");
    for l in [asha, bala, chen] {
        assert!(l.import_cloud(file.clone()).unwrap().same, "and nobody has anything more to write");
    }
}

#[test]
fn nobody_removed_is_listed_and_a_deleted_group_takes_them_along() {
    let (gid, p) = group(&["bala"]);
    let (asha, bala) = (&p[0], &p[1]);
    bala.set_pay_id(gid.clone(), "bala@okbank".into()).unwrap();
    sync(asha, bala, &gid);
    asha.remove_member(gid.clone(), "bala".into()).unwrap();
    assert_eq!(ids(asha, &gid), "");
    let invite = asha.invite_code(gid.clone()).unwrap();
    bala.leave_group(gid.clone()).unwrap();
    bala.join_group(invite, "bala".into()).unwrap();
    assert_eq!(ids(bala, &gid), "");
}

#[test]
fn sharing_goes_to_every_group_in_that_currency_and_no_other() {
    let l = mem();
    let rupees = l.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    let euros = l.create_group("Paris".into(), "asha".into(), "EUR".into()).unwrap();
    let share = |id: &str| l.share_pay_id(id.into(), "INR".into()).unwrap();
    assert_eq!(share(""), 0);
    assert_eq!((share("asha@okbank"), share("asha@okbank")), (1, 0));
    assert_eq!((ids(&l, &rupees), ids(&l, &euros)), ("asha=asha@okbank".into(), "".into()));
    // a group made since gets it as well, and one no longer in rupees gives it back
    let flat = l.create_group("Flat".into(), "ash".into(), "INR".into()).unwrap();
    l.set_currency(rupees.clone(), "EUR".into()).unwrap();
    assert_eq!(share("asha@okbank"), 2);
    assert_eq!((ids(&l, &rupees), ids(&l, &flat)), ("".into(), "ash=asha@okbank".into()));
    assert_eq!((share(""), ids(&l, &flat)), (1, "".into()));
}

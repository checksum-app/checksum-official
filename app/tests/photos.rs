//! Bill photos between phones: passed on inside a nearby sync (taking turns, chunked under the
//! frame limit) and sealed into the cloud file, never readable outside the group.

use dac::ledger::Share;
use dac::photos::PhotoFile;
use dac::{Ledger, SyncSession};
use std::collections::HashMap;
use std::sync::Arc;

type Photos = HashMap<String, Vec<u8>>;

/// A session driven the way the app drives it: photos offered up front, the turn taken when
/// it comes (sending only what the peer lacks), arrivals stored after every frame.
fn sync_with_photos(
    a_led: &Arc<Ledger>, a_pics: Option<&mut Photos>,
    b_led: &Arc<Ledger>, b_pics: Option<&mut Photos>,
    gid: &str,
) -> (Arc<SyncSession>, Arc<SyncSession>) {
    let a = a_led.clone().sync_initiator(gid.into()).unwrap();
    let b = b_led.clone().sync_responder();
    let mut a_pics = a_pics;
    let mut b_pics = b_pics;
    if let Some(p) = a_pics.as_deref() {
        a.set_photos(p.keys().cloned().collect());
    }
    let mut to_b = a.start().unwrap();
    let mut to_a: Vec<Vec<u8>> = vec![];
    let mut b_offered = false;
    fn turn(s: &SyncSession, mine: &Photos) -> Vec<Vec<u8>> {
        let Some(theirs) = s.photo_turn() else { return vec![] };
        let mut out = vec![];
        for (k, v) in mine {
            if !theirs.contains(k) {
                out.extend(s.send_photo(k.clone(), v.clone()).unwrap());
            }
        }
        out.extend(s.finish_photos().unwrap());
        out
    }
    for _ in 0..10_000 {
        for f in std::mem::take(&mut to_b) {
            assert!(f.len() <= 65535);
            to_a.extend(b.on_frame(f).unwrap());
            if let Some(p) = b_pics.as_deref_mut() {
                // the responder learns its group from the first frame
                if !b_offered && b.summary().group_id.is_some() {
                    b.set_photos(p.keys().cloned().collect());
                    b_offered = true;
                }
                for got in b.take_photos() {
                    p.insert(got.key, got.data);
                }
                to_a.extend(turn(&b, p));
            }
        }
        for f in std::mem::take(&mut to_a) {
            assert!(f.len() <= 65535);
            to_b.extend(a.on_frame(f).unwrap());
            if let Some(p) = a_pics.as_deref_mut() {
                for got in a.take_photos() {
                    p.insert(got.key, got.data);
                }
                to_b.extend(turn(&a, p));
            }
        }
        if a.is_done() && b.is_done() && to_a.is_empty() && to_b.is_empty() {
            return (a, b);
        }
    }
    panic!("sync did not finish");
}

fn pair() -> (Arc<Ledger>, Arc<Ledger>, String) {
    let asha = Ledger::open(":memory:".into()).unwrap();
    let bala = Ledger::open(":memory:".into()).unwrap();
    let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
    bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
    (asha, bala, gid)
}

fn jpeg(seed: u8, len: usize) -> Vec<u8> {
    (0..len).map(|i| (i as u8).wrapping_mul(31).wrapping_add(seed)).collect()
}

#[test]
fn photos_go_both_ways_in_turn_and_only_what_is_missing() {
    let (asha, bala, gid) = pair();
    let mut a: Photos = HashMap::from([("e1~1~0~2".into(), jpeg(1, 230_000)), ("e1~1~1~2".into(), jpeg(2, 10)), ("shared".into(), jpeg(3, 500))]);
    let mut b: Photos = HashMap::from([("e2~5~0~1".into(), jpeg(4, 120_000)), ("shared".into(), jpeg(3, 500))]);
    let (s1, s2) = sync_with_photos(&bala, Some(&mut b), &asha, Some(&mut a), &gid);
    assert!(s1.is_done() && s2.is_done());
    assert_eq!(a.len(), 4);
    assert_eq!(a, b, "both hold every photo, byte for byte");
    // the join request still went through alongside them
    assert_eq!(asha.detail(gid.clone()).unwrap().join_requests.len(), 1);

    // nothing new: the next sync sends no photo bytes, and still finishes
    let before = a.clone();
    sync_with_photos(&asha, Some(&mut a), &bala, Some(&mut b), &gid);
    assert_eq!(a, before);
}

#[test]
fn a_phone_that_does_not_pass_photos_on_still_syncs_with_one_that_does() {
    let (asha, bala, gid) = pair();
    let mut a: Photos = HashMap::from([("e1~1~0~1".into(), jpeg(1, 90_000))]);
    // either side may be the older one
    sync_with_photos(&bala, None, &asha, Some(&mut a), &gid);
    let req = asha.detail(gid.clone()).unwrap().join_requests;
    asha.approve_join(gid.clone(), req[0].key.clone()).unwrap();
    let (s1, s2) = sync_with_photos(&asha, Some(&mut a), &bala, None, &gid);
    assert!(s1.is_done() && s2.is_done());
    assert!(bala.groups().unwrap()[0].is_member);
    assert_eq!(a.len(), 1);
}

#[test]
fn cloud_photo_sections_open_only_for_their_group() {
    let (asha, bala, gid) = pair();
    let other = asha.create_group("Other".into(), "asha".into(), "INR".into()).unwrap();
    let photos = vec![PhotoFile { key: "e1~1~0~1".into(), data: jpeg(9, 70_000) }];
    let sealed = asha.seal_photos(gid.clone(), photos.clone()).unwrap();
    let opened = bala.open_photos(gid.clone(), sealed.clone());
    assert_eq!(opened.len(), 1);
    assert_eq!((opened[0].key.as_str(), &opened[0].data), ("e1~1~0~1", &photos[0].data));
    assert!(asha.open_photos(other, sealed.clone()).is_empty(), "another group's key");
    let mut bad = sealed.clone();
    let n = bad.len();
    bad[n - 3] ^= 1;
    assert!(bala.open_photos(gid.clone(), bad).is_empty(), "tampered");
    assert!(bala.open_photos(gid.clone(), sealed[..40].to_vec()).is_empty(), "cut short");
    assert!(bala.open_photos(gid, b"leftover tail of an older file".to_vec()).is_empty());
}

#[test]
fn photos_follow_expenses_that_stand() {
    let (asha, _bala, gid) = pair();
    let s = |n: &str, a: i64| Share { name: n.into(), amount: a };
    let keep = asha.add_expense(gid.clone(), Some("Dinner".into()), vec![s("asha", 1000)], vec![s("asha", 1000)]).unwrap();
    let gone = asha.add_expense(gid.clone(), Some("Taxi".into()), vec![s("asha", 500)], vec![s("asha", 500)]).unwrap();
    asha.add_payment(gid.clone(), "asha".into(), "asha".into(), 1, None).ok();
    asha.delete_item(gid.clone(), gone.clone()).unwrap();
    let objs = asha.photo_objects(gid).unwrap();
    assert!(objs.contains(&keep));
    assert!(!objs.contains(&gone), "deleted");
    assert_eq!(objs.len(), 1, "payments and members carry no bill");
}

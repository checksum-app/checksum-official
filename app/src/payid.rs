//! Where people can be paid (a UPI ID), for those who choose to let their group have it.
//!
//! It isn't an entry: the history is for good, and this has to be something a person can change or
//! take back. It travels beside the entries instead (with the Bye of a nearby sync, and in updates
//! and cloud files), and each phone keeps only the latest from each device key. An empty id says
//! it was taken back, and replaces the one before it like any other.
//!
//! Money follows it, so it's signed by its owner's key: whoever passes it on can't put their own
//! in its place, and an old one can't come back over a newer one.

use crate::ledger::{invalid, now_ms, DacError, Inner, Ledger};
use ledger_core::{h, sign, verify};
use serde::{Deserialize, Serialize};
use serde_bytes::ByteBuf;
use std::collections::BTreeMap;

/// Longest id taken, in characters.
const ID_MAX: usize = 100;
/// Most sent or taken at once: they have to fit in one sync frame, at some 250 bytes each.
const AT_ONCE: usize = 200;

/// One person's word on where to pay them, as sent and stored.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct PayId {
    /// The device key it's from, and that signed it.
    pub who: ByteBuf,
    /// "" when taken back.
    pub id: String,
    pub at: i64,
    pub sig: ByteBuf,
}

/// Where one person in the group says they can be paid.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PayIdOf {
    pub name: String,
    pub id: String,
}

fn digest(gid: &str, who: &str, id: &str, at: i64) -> Result<String, DacError> {
    h(&("checksum/pay-id/v1", gid, who, id, at)).map_err(|e| invalid(e.to_string()))
}

/// Nothing (taken back), or something short with no spaces or control characters in it. What it
/// means is for whoever pays with it to check.
fn id_ok(id: &str) -> bool {
    id.len() <= ID_MAX && id.bytes().all(|b| b.is_ascii_graphic())
}

impl Ledger {
    /// Lets the group have this person's `id`; "" takes it back. True if that's a change.
    pub fn set_pay_id(&self, gid: String, id: String) -> Result<bool, DacError> {
        self.lock().say_pay_id(&gid, id.trim())
    }
}

#[uniffi::export]
impl Ledger {
    /// Lets every group kept in `currency` have this person's `id`, and takes back whatever the
    /// others were given; "" takes it back everywhere. Returns how many groups that changed.
    pub fn share_pay_id(&self, id: String, currency: String) -> Result<u32, DacError> {
        let inner = self.lock();
        let mut changed = 0;
        for (gid, g) in &inner.groups {
            let id = if g.row.currency == currency { id.trim() } else { "" };
            changed += inner.say_pay_id(gid, id)? as u32;
        }
        Ok(changed)
    }

    /// The ids people in the group have shared, this phone's own included. Nobody who was removed.
    pub fn pay_ids(&self, gid: String) -> Result<Vec<PayIdOf>, DacError> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let (mem, gone) = (g.replica.member_keys(), g.replica.removed_members());
        // someone with two phones: whichever they said it on last
        let mut latest: BTreeMap<String, PayId> = BTreeMap::new();
        for p in inner.store.pay_ids(&gid)? {
            let Some(name) = mem.get(&hex::encode(&p.who)).filter(|n| !gone.contains(*n)) else { continue };
            if latest.get(name).is_none_or(|o| o.at < p.at) {
                latest.insert(name.clone(), p);
            }
        }
        Ok(latest.into_iter().filter(|(_, p)| !p.id.is_empty()).map(|(name, p)| PayIdOf { name, id: p.id }).collect())
    }
}

impl Inner {
    fn say_pay_id(&self, gid: &str, id: &str) -> Result<bool, DacError> {
        if !id_ok(id) {
            return Err(invalid("That doesn't look like a payment ID"));
        }
        let g = self.group(gid)?;
        let old = self.store.pay_ids(gid)?.into_iter().find(|p| hex::encode(&p.who) == g.pk);
        if old.as_ref().map_or("", |p| p.id.as_str()) == id {
            return Ok(false);
        }
        // (later than the one it replaces, also if this phone's clock was put back since)
        let at = now_ms().max(old.map_or(0, |p| p.at.saturating_add(1)));
        let sig = sign(&g.key, &digest(gid, &g.pk, id, at)?).map_err(|e| invalid(e.to_string()))?;
        let bytes = |s: &str| hex::decode(s).map(ByteBuf::from).map_err(|e| invalid(e.to_string()));
        self.store.set_pay_id(gid, &PayId { who: bytes(&g.pk)?, id: id.to_string(), at, sig: bytes(&sig)? })?;
        Ok(true)
    }

    /// What to pass on: this phone's own first, then everyone's.
    pub(crate) fn pay_ids_to_send(&self, gid: &str) -> Result<Vec<PayId>, DacError> {
        let me = self.group(gid)?.pk.clone();
        let mut all = self.store.pay_ids(gid)?;
        all.sort_by_key(|p| hex::encode(&p.who) != me);
        all.truncate(AT_ONCE);
        Ok(all)
    }

    /// Takes in what another phone passed on, after its entries (which say whose key is whose).
    /// Returns how many were news, and whether `theirs` had all that's known here.
    pub(crate) fn take_pay_ids(&self, gid: &str, theirs: &[PayId]) -> Result<(u32, bool), DacError> {
        let theirs = &theirs[..theirs.len().min(AT_ONCE)];
        let r = &self.group(gid)?.replica;
        let (mem, agents) = (r.member_keys(), r.agent_keys());
        let mut known: BTreeMap<Vec<u8>, i64> = self.store.pay_ids(gid)?.into_iter().map(|p| (p.who.into_vec(), p.at)).collect();
        let mut news = 0;
        for p in theirs {
            let who = hex::encode(&p.who);
            if !mem.contains_key(&who) || agents.contains_key(&who) || !id_ok(&p.id) || known.get(p.who.as_ref() as &[u8]).is_some_and(|at| *at >= p.at) {
                continue;
            }
            if !verify(&who, &digest(gid, &who, &p.id, p.at)?, &hex::encode(&p.sig)).unwrap_or(false) {
                continue;
            }
            self.store.set_pay_id(gid, p)?;
            known.insert(p.who.to_vec(), p.at);
            news += 1;
        }
        let all = known.iter().take(AT_ONCE).all(|(who, at)| theirs.iter().any(|p| p.who.as_ref() as &[u8] == who.as_slice() && p.at >= *at));
        Ok((news, all))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Someone in the group, who may pass on what they like, can't have money meant for another
    /// sent to themself; nor can a stranger get an id in.
    #[test]
    fn only_its_owner_can_set_an_id() {
        let mem = || Ledger::open(":memory:".into()).unwrap();
        let (asha, bala, chen) = (mem(), mem(), mem());
        let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
        for (l, n) in [(&bala, "bala"), (&chen, "chen")] {
            l.join_group(asha.invite_code(gid.clone()).unwrap(), n.into()).unwrap();
        }
        asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();
        bala.set_pay_id(gid.clone(), "bala@okbank".into()).unwrap();
        chen.set_pay_id(gid.clone(), "chen@okbank".into()).unwrap();
        let sent = |l: &Ledger| l.lock().pay_ids_to_send(&gid).unwrap().remove(0);
        let good = sent(&bala);
        let take = |p: PayId| asha.lock().take_pay_ids(&gid, &[p]).unwrap().0;

        assert_eq!(take(PayId { id: "thief@okbank".into(), ..good.clone() }), 0, "another id under bala's signature");
        assert_eq!(take(PayId { at: good.at + 1, ..good.clone() }), 0, "the same, made out to be newer");
        assert_eq!(take(PayId { who: sent(&chen).who, ..good.clone() }), 0);
        assert_eq!(take(sent(&chen)), 0, "chen hasn't been let in");
        assert_eq!(take(PayId { sig: ByteBuf::from(vec![0; 3]), ..good.clone() }), 0);
        assert_eq!(take(PayId { who: ByteBuf::from(vec![7; 5]), ..good.clone() }), 0);
        assert!(asha.pay_ids(gid.clone()).unwrap().is_empty());

        // one signed for another group is no good here
        let other = bala.create_group("Flat".into(), "bala".into(), "INR".into()).unwrap();
        {
            let inner = bala.lock();
            let g = inner.group(&gid).unwrap();
            let sig = sign(&g.key, &digest(&other, &g.pk, "bala@old", good.at + 5).unwrap()).unwrap();
            assert_eq!(take(PayId { id: "bala@old".into(), at: good.at + 5, sig: ByteBuf::from(hex::decode(sig).unwrap()), who: good.who.clone() }), 0);
        }

        assert_eq!((take(good.clone()), take(good)), (1, 0), "bala's own word counts, once");
        assert_eq!(asha.pay_ids(gid.clone()).unwrap(), [PayIdOf { name: "bala".into(), id: "bala@okbank".into() }]);
        asha.accept_member_card(chen.member_card(gid.clone()).unwrap()).unwrap();
        assert_eq!(take(sent(&chen)), 1, "let in, chen's counts too");
    }

    /// The most that's sent at once fits in one sync frame.
    #[test]
    fn a_full_set_fits_in_a_frame() {
        let p = PayId { who: ByteBuf::from(vec![255; 32]), id: "x".repeat(ID_MAX), at: i64::MAX, sig: ByteBuf::from(vec![255; 64]) };
        let n = serde_ipld_dagcbor::to_vec(&vec![p; AT_ONCE]).unwrap().len();
        assert!(n < 56_000, "{n}");
    }
}

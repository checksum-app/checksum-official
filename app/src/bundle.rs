//! Updates file: everything this phone holds for a group, encrypted with the group secret,
//! so it can travel over any channel (WhatsApp, Telegram, email, a USB stick). This is the
//! no-server answer to "we're on mobile data": carriers' NAT means phones can't connect to
//! each other directly, but they can always pass a file. Importing is idempotent and every
//! entry is still verified by the replica, exactly as in a live sync.
//!
//! Layout: "DACX2" | nonce (12) | tag (16, finds the group like the sync tag frame) |
//! ChaCha20-Poly1305(key = sha256("dac/bundle/v1" || secret), aad = the 33-byte header)
//! of the raw-DEFLATE-compressed CBOR Bundle ("DACX1" files are the same, uncompressed).
//!
//! A group's cloud file is an updates file that also carries receipts ([Seen]): each phone that
//! reads it says what it holds, so the person who wrote a change can see who has it.
//!
//! The same bytes travel as text ("DACU1:" + base64url): pasteable in any chat, or split
//! across an animated QR code by the app, so no file or network is needed at all.

use crate::ledger::{invalid, now_ms, DacError, Inner, Ledger};
use crate::payid::PayId;
use crate::store::SyncRow;
use crate::sync::{tag, JoinAsk};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::ChaCha20Poly1305;
use ledger_core::replica::Envelope;
use serde::{Deserialize, Serialize};
use serde_bytes::ByteBuf;
use sha2::{Digest, Sha256};
use std::collections::HashSet;

const MAGIC: &[u8; 5] = b"DACX2";
const MAGIC_V1: &[u8; 5] = b"DACX1";
const HEADER: usize = 5 + 12 + 16;
const TEXT: &str = "DACU1:";
/// Inflated size limit, so a hostile file can't exhaust memory.
const MAX_PLAIN: usize = 64 * 1024 * 1024;

#[derive(Serialize, Deserialize)]
struct Bundle {
    /// Sender's device key and name, for "last synced with" and join requests.
    who: String,
    name: String,
    join: Option<JoinAsk>,
    /// Sender's data fingerprint: if ours matches after importing, we hold the same data.
    fp: String,
    entries: Vec<(ByteBuf, ByteBuf)>,
    /// Cloud files only: every phone's latest receipt the writer knew of, its own included.
    /// (Phones from before receipts skip the field, and leave it out when they write.)
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    seen: Vec<Seen>,
    /// The payment ids people chose to share (see [crate::payid]).
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pay: Vec<PayId>,
}

/// A receipt in a cloud file: phone [who] (its device key) held the history with fingerprint
/// [fp] from [at] on. Equal to this phone's fingerprint: that phone has everything this one has.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Seen {
    pub who: String,
    pub name: String,
    pub fp: String,
    pub at: i64,
    /// The newest entries it held: having them means having everything before them too, so
    /// these few say, for every item in the group, whether that phone has it.
    #[serde(default)]
    pub heads: Vec<String>,
}

/// Most receipts kept per group: a file's writer could put in any number.
const MAX_SEEN: usize = 256;
/// Most heads read from one receipt: phones that keep in touch have a handful.
const MAX_HEADS: usize = 1024;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImportSummary {
    pub group_id: String,
    pub group_name: String,
    pub from_name: String,
    pub received: u32,
    /// Nothing of this phone's is missing from the file, and it has no join request to send: no
    /// need to write it back. (The file may hold more, from a newer version of the app.)
    pub same: bool,
    /// The file carried a join request (only the creator's phone keeps those).
    pub asked: bool,
    /// Cloud files: how many other phones turned out to hold more than was known here, and how
    /// many payment ids were new.
    pub seen: u32,
}

fn cipher(secret: &[u8; 32]) -> ChaCha20Poly1305 {
    let key: [u8; 32] = Sha256::new().chain_update(b"dac/bundle/v1").chain_update(secret).finalize().into();
    ChaCha20Poly1305::new(&key.into())
}

fn wire(e: &Envelope) -> (ByteBuf, ByteBuf) {
    let (b, s) = crate::store::to_wire(e);
    (ByteBuf::from(b), ByteBuf::from(s))
}

fn seal(secret: &[u8; 32], bundle: &Bundle) -> Result<Vec<u8>, DacError> {
    let cbor = serde_ipld_dagcbor::to_vec(bundle).map_err(|e| invalid(e.to_string()))?;
    // Entries are mostly repeated hex keys and ids: compresses several-fold.
    let plain = miniz_oxide::deflate::compress_to_vec(&cbor, 9);
    let mut nonce = [0u8; 12];
    getrandom::fill(&mut nonce).map_err(|e| invalid(e.to_string()))?;
    let mut out = MAGIC.to_vec();
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&tag(secret, &nonce));
    let sealed = cipher(secret)
        .encrypt(&nonce.into(), Payload { msg: &plain, aad: &out })
        .map_err(|_| invalid("couldn't encrypt"))?;
    out.extend_from_slice(&sealed);
    Ok(out)
}

#[uniffi::export]
impl Ledger {
    /// An encrypted file with every entry of the group, to send over any messenger.
    pub fn export_updates(&self, gid: String) -> Result<Vec<u8>, DacError> {
        let (secret, bundle) = self.bundle(&gid)?;
        seal(&secret, &bundle)
    }

    /// Merge an updates file from another member. Safe to import the same file twice.
    pub fn import_updates(&self, data: Vec<u8>) -> Result<ImportSummary, DacError> {
        self.import_via(data, "file")
    }

    /// Which of this phone's groups an updates file is for, read off its header without
    /// importing it. None: it isn't an updates file, or its group isn't on this phone.
    pub fn updates_file_group(&self, data: Vec<u8>) -> Option<String> {
        if data.len() < HEADER + 16 || (&data[..5] != MAGIC && &data[..5] != MAGIC_V1) {
            return None;
        }
        let (nonce, t) = (&data[5..17], &data[17..33]);
        let inner = self.lock();
        inner.groups.values().find(|g| tag(&g.row.secret, nonce) == t).map(|g| g.row.id.clone())
    }

    /// Merge the group's shared cloud file (see the cloud sync plugin): the same file format,
    /// recorded as a sync "via cloud". The file holds whatever its last writer knew.
    pub fn import_cloud(&self, data: Vec<u8>) -> Result<ImportSummary, DacError> {
        self.import_via(data, "cloud")
    }

    /// What to write to the group's cloud file: the updates file, with the receipts.
    pub fn export_cloud(&self, gid: String) -> Result<Vec<u8>, DacError> {
        let (secret, mut bundle) = self.bundle(&gid)?;
        bundle.seen = self.lock().receipts(&gid, &bundle.who, &bundle.name, &bundle.fp)?;
        seal(&secret, &bundle)
    }
}

impl Ledger {
    /// Everything this phone holds of the group, and the secret to seal it with.
    fn bundle(&self, gid: &str) -> Result<([u8; 32], Bundle), DacError> {
        let inner = self.lock();
        let fp = inner.fingerprint(gid)?;
        let g = inner.group(gid)?;
        let is_member = g.replica.member_keys().contains_key(&g.pk);
        let bundle = Bundle {
            who: g.pk.clone(),
            name: g.row.my_name.clone(),
            join: (!is_member).then(|| JoinAsk { name: g.row.my_name.clone(), key: g.pk.clone() }),
            fp,
            entries: g.replica.envelopes().into_iter().map(wire).collect(),
            seen: vec![],
            pay: inner.pay_ids_to_send(gid)?,
        };
        Ok((g.row.secret, bundle))
    }

    fn import_via(&self, data: Vec<u8>, via: &str) -> Result<ImportSummary, DacError> {
        if data.len() < HEADER + 16 || (&data[..5] != MAGIC && &data[..5] != MAGIC_V1) {
            return Err(invalid("That isn't a Checksum updates file"));
        }
        let compressed = &data[..5] == MAGIC;
        let (header, sealed) = data.split_at(HEADER);
        let (nonce, t) = (&header[5..17], &header[17..33]);
        let mut inner = self.lock();
        let (gid, secret) = inner
            .groups
            .values()
            .find(|g| tag(&g.row.secret, nonce) == t)
            .map(|g| (g.row.id.clone(), g.row.secret))
            .ok_or_else(|| invalid("This file is for a group that isn't on this phone. Join the group first."))?;
        let nonce: [u8; 12] = nonce.try_into().unwrap();
        let plain = cipher(&secret)
            .decrypt(&nonce.into(), Payload { msg: sealed, aad: header })
            .map_err(|_| invalid("The file is damaged"))?;
        let plain = if compressed {
            miniz_oxide::inflate::decompress_to_vec_with_limit(&plain, MAX_PLAIN).map_err(|_| invalid("The file is damaged"))?
        } else {
            plain
        };
        let b: Bundle = serde_ipld_dagcbor::from_slice(&plain).map_err(|_| invalid("The file is damaged"))?;
        let asked = b.join.is_some();
        if let Some(j) = &b.join {
            inner.record_join(&gid, &j.name, &j.key)?;
        }
        let entries: Vec<Envelope> = b.entries.iter().filter_map(|(x, y)| crate::store::from_wire(x, y)).collect();
        let in_file: HashSet<String> = entries.iter().map(|e| e.id.clone()).collect();
        let received = inner.receive(&gid, entries)?;
        let (paid_at, pay_all) = inner.take_pay_ids(&gid, &b.pay)?;
        let who = (b.who.len() == 64).then_some(b.who.as_str());
        let fp = inner.fingerprint(&gid)?;
        // Our own last write read back (a shared cloud file) isn't a sync with anyone.
        let mine = who.is_some_and(|k| k == inner.group(&gid).map(|g| g.pk.as_str()).unwrap_or(""));
        let mut more = false;
        if !mine {
            inner.record_sync(&gid, who, &b.name, 0, received, via, &fp, &b.fp)?;
            // (whoever wrote a file has everything in it, also on a version from before receipts)
            if let Some(k) = who {
                more = inner.note_held(&gid, k, in_file.iter().map(String::as_str))?;
            }
        }
        let g = inner.group(&gid)?;
        let from_name = who.and_then(|k| g.replica.member_keys().get(k).cloned()).unwrap_or(b.name);
        // What this phone can't take in (a newer version wrote it) stays in the file: written back
        // without it, the phone it came from would put it in again, over and over.
        // A phone waiting to be let in always has something to say: its join request.
        let ids = g.replica.store_ids();
        let same = g.replica.member_keys().contains_key(&g.pk) && ids.is_subset(&in_file);
        // ... and a receipt alone isn't worth writing over what this phone couldn't take in
        let extra = !in_file.is_subset(&ids);
        let group_name = g.row.name.clone();
        let (mut seen, mut current) = (0, true);
        if via == "cloud" {
            let me = inner.group(&gid)?.pk.clone();
            (seen, current) = inner.take_receipts(&gid, &me, who.unwrap_or(""), &fp, b.seen)?;
            seen += more as u32 + paid_at;
        }
        // (a cloud file without this phone's receipt as it stands now, or without a payment id
        // someone shared, gets it: written back)
        Ok(ImportSummary { group_id: gid, group_name, from_name, received, same: same && ((current && pay_all) || extra), asked, seen })
    }
}

impl Inner {
    /// Takes in a cloud file's receipts: remembered to pass on, and each newer one recorded
    /// as that phone's latest sync. Returns how many were news, and whether the file
    /// already holds this phone's own receipt for what it holds now ([fp]).
    fn take_receipts(&mut self, gid: &str, me: &str, writer: &str, fp: &str, seen: Vec<Seen>) -> Result<(u32, bool), DacError> {
        let now = now_ms();
        let rows = self.store.syncs(gid)?;
        let (mut news, mut current) = (0, false);
        for mut s in seen.into_iter().take(MAX_SEEN) {
            if s.who.len() != 64 || s.fp.len() > 64 || s.name.chars().count() > 100 {
                continue;
            }
            s.at = s.at.min(now); // a clock running ahead mustn't outrank every later receipt
            s.heads.truncate(MAX_HEADS);
            // (whatever its time: what a phone was ever seen to hold, it holds)
            let more = s.who != me && self.note_held(gid, &s.who, s.heads.iter().map(String::as_str))?;
            news += more as u32;
            let map = self.cloud_seen.entry(gid.to_string()).or_default();
            if s.who == me {
                current = s.fp == fp;
                // (after a restart: what this phone said before, and since when)
                map.entry(s.who.clone()).or_insert(s);
                continue;
            }
            if map.get(&s.who).is_some_and(|old| old.at >= s.at) {
                continue;
            }
            map.insert(s.who.clone(), s.clone());
            if map.len() > MAX_SEEN {
                map.remove(&s.who);
                continue;
            }
            // the writer's own word was just recorded, first hand; and a newer sync beats an older receipt
            if s.who == writer || rows.iter().any(|r| r.peer == s.who && r.at_ms >= s.at) {
                continue;
            }
            let row = SyncRow { peer: s.who, name: s.name, at_ms: s.at, sent: 0, received: 0, via: "cloud".into(), fp: fp.into(), peer_fp: s.fp };
            self.store.record_sync(gid, &row)?;
            news += !more as u32;
        }
        Ok((news, current))
    }

    /// Phone `peer` turns out to hold the entries `ids`. True if that's more than was known.
    pub(crate) fn note_held<'a>(&self, gid: &str, peer: &str, ids: impl Iterator<Item = &'a str>) -> Result<bool, DacError> {
        let new: Vec<&'a str> = ids.collect();
        let known = self.store.peer_heads(gid)?.remove(peer).unwrap_or_default();
        let r = &self.group(gid)?.replica;
        let heads = r.held_heads(&r.held(&HashSet::new(), new.into_iter().chain(known.iter().map(String::as_str))));
        if heads == known {
            return Ok(false);
        }
        self.store.set_peer_heads(gid, peer, &heads)?;
        Ok(true)
    }

    /// The receipts to write: everyone's latest, and this phone's own for what it holds now.
    fn receipts(&mut self, gid: &str, me: &str, name: &str, fp: &str) -> Result<Vec<Seen>, DacError> {
        let heads = self.group(gid)?.replica.heads_all();
        let map = self.cloud_seen.entry(gid.to_string()).or_default();
        let at = map.get(me).filter(|s| s.fp == fp).map(|s| s.at).unwrap_or_else(now_ms);
        map.insert(me.to_string(), Seen { who: me.to_string(), name: name.to_string(), fp: fp.to_string(), at, heads });
        Ok(map.values().cloned().collect())
    }
}

#[uniffi::export]
impl Ledger {

    /// The updates file as text ("DACU1:..."), for copy-paste or an animated QR code.
    pub fn export_updates_text(&self, gid: String) -> Result<String, DacError> {
        Ok(format!("{TEXT}{}", URL_SAFE_NO_PAD.encode(self.export_updates(gid)?)))
    }

    /// Import from text: the code may sit inside a longer pasted message.
    pub fn import_updates_text(&self, text: String) -> Result<ImportSummary, DacError> {
        let start = text.find(TEXT).ok_or_else(|| invalid("That isn't an updates code"))?;
        let body: String = text[start + TEXT.len()..].chars().take_while(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_').collect();
        let bytes = URL_SAFE_NO_PAD.decode(body).map_err(|_| invalid("That updates code is incomplete"))?;
        self.import_updates(bytes)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ledger::{now_ms, Share, SyncStatus};
    use serde_json::json;
    use std::collections::BTreeMap;

    /// Two people on one cloud file, one of them on a newer version of the app. The other's phone
    /// can't take in the newer one's entries; writing the file back without them had the newer one
    /// put them in again, and so on, the whole file up and down for as long as both were open.
    #[test]
    fn a_file_holding_more_than_this_phone_can_read_is_left_as_it_is() {
        let mem = || Ledger::open(":memory:".into()).unwrap();
        let (asha, bala) = (mem(), mem());
        let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
        bala.join_group(asha.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
        asha.accept_member_card(bala.member_card(gid.clone()).unwrap()).unwrap();

        // asha's phone has been updated, and she used something bala's has never heard of
        let (secret, mut file) = asha.bundle(&gid).unwrap();
        {
            let inner = asha.lock();
            let g = inner.group(&gid).unwrap();
            file.entries.push(wire(&g.replica.make(&g.key, &g.pk, "BUDGET", "b-1", BTreeMap::from([("limit".to_string(), json!(5000))]), now_ms())));
        }
        file.fp = "what asha's phone makes of all that".into();
        let read = |l: &Ledger| l.import_cloud(seal(&secret, &file).unwrap()).unwrap();

        assert!(read(&bala).same, "nothing of bala's is missing from it");
        assert!(bala.groups().unwrap()[0].needs_update, "and it does say where the rest comes from");
        // with something of its own to add, it does write
        bala.add_expense(gid.clone(), None, vec![Share { name: "bala".into(), amount: 100 }], vec![Share { name: "asha".into(), amount: 100 }]).unwrap();
        assert!(!read(&bala).same);
    }

    /// Whoever reads a cloud file adds a receipt and writes it back, once; the receipts travel
    /// on, so the phone that made a change sees who has it, also when others wrote the file since.
    #[test]
    fn a_cloud_file_tells_its_writer_who_has_the_changes() {
        let mem = || Ledger::open(":memory:".into()).unwrap();
        let (asha, bala, chen) = (mem(), mem(), mem());
        let gid = asha.create_group("Goa".into(), "asha".into(), "INR".into()).unwrap();
        for (l, n) in [(&bala, "bala"), (&chen, "chen")] {
            l.join_group(asha.invite_code(gid.clone()).unwrap(), n.into()).unwrap();
            asha.accept_member_card(l.member_card(gid.clone()).unwrap()).unwrap();
        }
        // everyone starts from the same history
        let start = asha.export_cloud(gid.clone()).unwrap();
        bala.import_cloud(start.clone()).unwrap();
        chen.import_cloud(start).unwrap();
        // who has the item, and who doesn't yet, as [l] knows it
        let has = |l: &Ledger, obj: &str| {
            let a = l.detail(gid.clone()).unwrap().activity.into_iter().find(|a| a.obj == obj).unwrap();
            (a.has_it.join(" "), a.not_yet.join(" "))
        };
        let is = |a: &str, b: &str| (a.to_string(), b.to_string());
        let status = |l: &Ledger, who: &str| l.detail(gid.clone()).unwrap().peers.into_iter().find(|p| p.name == who).unwrap().status;

        let dinner = bala.add_expense(gid.clone(), None, vec![Share { name: "bala".into(), amount: 900 }], vec![Share { name: "asha".into(), amount: 900 }]).unwrap();
        assert_eq!(has(&bala, &dinner), is("", "asha chen"));
        let f1 = bala.export_cloud(gid.clone()).unwrap();
        let s = asha.import_cloud(f1).unwrap();
        assert!(s.received > 0 && !s.same, "asha takes the change in, and writes back to say so");
        assert_eq!(has(&asha, &dinner), is("bala", "chen"), "whoever wrote it has it");
        let f2 = asha.export_cloud(gid.clone()).unwrap();
        let s = bala.import_cloud(f2.clone()).unwrap();
        assert!(s.same, "bala's own receipt is in it already: nothing to write");
        assert!(s.seen > 0, "news for the screen, though no entry came in");
        assert_eq!(has(&bala, &dinner), is("asha", "chen"));
        assert_eq!(status(&bala, "asha"), SyncStatus::InSync);
        assert_ne!(status(&bala, "chen"), SyncStatus::InSync, "chen hasn't read it yet");

        // chen writes the file next; asha's receipt goes along with it
        assert!(!chen.import_cloud(f2).unwrap().same);
        let f3 = chen.export_cloud(gid.clone()).unwrap();
        let s = bala.import_cloud(f3.clone()).unwrap();
        assert!(s.same);
        assert_eq!(status(&bala, "chen"), SyncStatus::InSync);
        assert_eq!(status(&bala, "asha"), SyncStatus::InSync, "still known, though chen wrote over asha's file");
        assert_eq!(has(&bala, &dinner), is("asha chen", ""));
        assert_eq!(bala.import_cloud(f3.clone()).unwrap().seen, 0, "the same file again is no news");
        // and it settles: nobody has anything more to write
        assert!(asha.import_cloud(f3.clone()).unwrap().same);
        assert!(chen.import_cloud(f3).unwrap().same);

        // a new change: until they read it, the others are behind again
        let cab = bala.add_expense(gid.clone(), None, vec![Share { name: "bala".into(), amount: 100 }], vec![Share { name: "chen".into(), amount: 100 }]).unwrap();
        assert_eq!(status(&bala, "asha"), SyncStatus::Behind);
        assert_eq!((has(&bala, &cab), has(&bala, &dinner)), (is("", "asha chen"), is("asha chen", "")), "only the new item is unread");
        // ... and so does an edit: they have the old version
        bala.save_expense(gid.clone(), Some(dinner.clone()), None, vec![Share { name: "bala".into(), amount: 800 }], vec![Share { name: "asha".into(), amount: 800 }], vec![], None).unwrap();
        assert_eq!(has(&bala, &dinner), is("", "asha chen"));
    }

    /// Receipts don't trouble a phone from before them, and its files still open here.
    #[test]
    fn receipts_and_older_phones_understand_each_other() {
        #[derive(Serialize, Deserialize)]
        struct Old {
            who: String,
            name: String,
            join: Option<JoinAsk>,
            fp: String,
            entries: Vec<(ByteBuf, ByteBuf)>,
        }
        let seen = vec![Seen { who: "a".repeat(64), name: "asha".into(), fp: "f".into(), at: 1, heads: vec![] }];
        let new = Bundle { who: "a".repeat(64), name: "asha".into(), join: None, fp: "f".into(), entries: vec![], seen, pay: vec![] };
        let old: Old = serde_ipld_dagcbor::from_slice(&serde_ipld_dagcbor::to_vec(&new).unwrap()).unwrap();
        assert_eq!(old.name, "asha");
        let back: Bundle = serde_ipld_dagcbor::from_slice(&serde_ipld_dagcbor::to_vec(&old).unwrap()).unwrap();
        assert!(back.seen.is_empty());
    }
}

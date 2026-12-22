//! Sync session: transport-agnostic and sans-IO. The platform moves opaque frames (each
//! at most 65535 bytes; the transport adds its own length prefix) over whatever link it
//! has — TCP on Wi-Fi, Bluetooth RFCOMM, a relay — and feeds received frames to
//! `on_frame`, writing back whatever comes out.
//!
//! Flow (both sides symmetric after the handshake; mirrors sync() in ledger_sim.py —
//! send the peer every entry it lacks):
//!   initiator -> Tag (cleartext: nonce + tag naming the group without revealing it)
//!   initiator -> Noise NNpsk0 msg 1        responder -> msg 2   (PSK from the group secret)
//!   both      -> Hello, Have(ids)…           (encrypted from here on)
//!   both      -> Entries(peer is missing)…   once the peer's last Have arrived
//!   both      -> Bye                         once entries went both ways; then close
//! The secret only proves "member of this group's invite"; every entry is still checked
//! by the replica (signature, permissions), so a bad peer can't forge anything.
//! Checkpoints are not exchanged yet (not in the Rust port; see CLAUDE.md).
//!
//! The Bye also carries the payment ids people chose to share (see [crate::payid]): it comes
//! after the entries, which say whose they are. Phones from before them skip the field.
//!
//! Bill photos (optional; both Hellos must say `pics`, so older phones never see the frames
//! below and sync exactly as before):
//!   both      -> Pics(keys it holds)…         on the peer's Hello
//!   initiator -> Pic(key, chunk)… PicsDone    its turn: entries both ways, peer's keys in
//!   responder -> Pic(key, chunk)… PicsDone    its turn: the initiator's PicsDone arrived
//! One side sends at a time, so neither blocks writing a large photo while the other is
//! writing too. Which photos to send (and how many, on a slow link) is the app's choice:
//! it reads `photo_turn`, passes each photo to `send_photo`, then calls `finish_photos`.
//! Bye waits for both PicsDone.

use crate::ledger::{invalid, is_key, DacError, Ledger};
use crate::payid::PayId;
use crate::photos::{PhotoFile, KEY_MAX};
use serde::{Deserialize, Serialize};
use serde_bytes::ByteBuf;
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

const NOISE: &str = "Noise_NNpsk0_25519_ChaChaPoly_BLAKE2s";
const MAGIC: &[u8; 4] = b"DAC1";
const PROTO: u32 = 2; // v2: Bye carries the sender's data fingerprint
pub const MAX_FRAME: usize = 65535;
const BUDGET: usize = 56_000; // plaintext per encrypted frame, leaving room for CBOR + AEAD tag
/// Largest entry, encoded: it goes whole, in a frame that also carries its signature, the message
/// around it and the AEAD tag.
pub(crate) const ENTRY_MAX: usize = MAX_FRAME - 512;
const IDS_PER_HAVE: usize = 1500;
const KEYS_PER_PICS: usize = 300;
/// Photo bytes per Pic frame.
const PIC_CHUNK: usize = 48_000;
/// Largest photo taken, and most photo bytes taken in one session.
const PIC_MAX: usize = 8 * 1024 * 1024;
const PICS_MAX: usize = 96 * 1024 * 1024;

#[derive(Serialize, Deserialize)]
pub(crate) struct JoinAsk {
    pub name: String,
    pub key: String,
}

#[derive(Serialize, Deserialize)]
enum Msg {
    /// `who`: the sender's device key for this group, so each side can show "last synced
    /// with Bala". A claim for display only; it authorises nothing.
    /// `pics`: the sender passes bill photos on (phones from before that leave it out).
    Hello { v: u32, join: Option<JoinAsk>, #[serde(default)] who: Option<String>, #[serde(default)] pics: bool },
    Have { ids: Vec<ByteBuf>, last: bool },
    Entries { items: Vec<(ByteBuf, ByteBuf)>, last: bool },
    /// Sent once entries went both ways, so `fp` is the sender's final state.
    Bye { fp: String, #[serde(default, skip_serializing_if = "Vec::is_empty")] pay: Vec<PayId> },
    /// The photos the sender holds, by key.
    Pics { keys: Vec<String>, last: bool },
    /// Part of one photo: `data` goes at byte `at` of `total`.
    Pic { key: String, at: u32, total: u32, data: ByteBuf },
    /// The sender has sent every photo it's going to.
    PicsDone,
}

fn psk(secret: &[u8; 32]) -> [u8; 32] {
    Sha256::new().chain_update(b"dac/psk/v1").chain_update(secret).finalize().into()
}

pub(crate) fn tag(secret: &[u8; 32], nonce: &[u8]) -> [u8; 16] {
    let d: [u8; 32] = Sha256::new().chain_update(b"dac/tag/v1").chain_update(secret).chain_update(nonce).finalize().into();
    d[..16].try_into().unwrap()
}

fn noise(secret: &[u8; 32], initiator: bool) -> Result<snow::HandshakeState, DacError> {
    let key = psk(secret);
    let b = snow::Builder::new(NOISE.parse().map_err(sync_err)?).psk(0, &key).map_err(sync_err)?;
    if initiator { b.build_initiator() } else { b.build_responder() }.map_err(sync_err)
}

fn sync_err(e: impl std::fmt::Display) -> DacError {
    DacError::Sync { msg: e.to_string() }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncSummary {
    pub group_id: Option<String>,
    /// The other person's name in the group, once known.
    pub peer_name: Option<String>,
    pub group_name: Option<String>,
    pub sent: u32,
    pub received: u32,
    pub done: bool,
}

enum Phase {
    AwaitTag,
    Handshake(Box<snow::HandshakeState>),
    Open(Box<snow::TransportState>),
    Closed,
}

struct St {
    initiator: bool,
    phase: Phase,
    group: Option<String>,
    peer_ids: HashSet<Vec<u8>>,
    got_have: bool,
    sent_entries: bool,
    got_entries: bool,
    sent_bye: bool,
    got_bye: bool,
    sent: u32,
    received: u32,
    peer_key: Option<String>,
    peer_join_name: Option<String>,
    peer_fp: String,
    logged: bool,
    /// Photos: ours on offer (None: this side doesn't pass photos on), the peer's (once its
    /// Hello said so, and once its whole list arrived), what's arriving and what's arrived.
    my_pics: Option<Vec<String>>,
    said_pics: bool,
    peer_pics: bool,
    peer_keys: Vec<String>,
    peer_keys_done: bool,
    sent_pics_done: bool,
    got_pics_done: bool,
    incoming: HashMap<String, Vec<u8>>,
    arrived: Vec<PhotoFile>,
    pic_bytes: usize,
}

#[derive(uniffi::Object)]
pub struct SyncSession {
    ledger: Arc<Ledger>,
    st: Mutex<St>,
}

impl St {
    fn new(initiator: bool, phase: Phase, group: Option<String>) -> Self {
        St {
            initiator, phase, group, peer_ids: HashSet::new(), got_have: false, sent_entries: false, got_entries: false, sent_bye: false, got_bye: false,
            sent: 0, received: 0, peer_key: None, peer_join_name: None, peer_fp: String::new(), logged: false,
            my_pics: None, said_pics: false, peer_pics: false, peer_keys: Vec::new(), peer_keys_done: false, sent_pics_done: false, got_pics_done: false,
            incoming: HashMap::new(), arrived: Vec::new(), pic_bytes: 0,
        }
    }

    /// Both sides pass photos on.
    fn pics(&self) -> bool {
        self.said_pics && self.peer_pics
    }

    /// Entries went both ways, and photos too if both pass them on: time to say Bye.
    fn ready_for_bye(&self) -> bool {
        self.sent_entries && self.got_entries && !self.sent_bye && (!self.pics() || (self.sent_pics_done && self.got_pics_done))
    }

    /// This side's turn to send photos (see the module notes).
    fn photo_turn(&self) -> bool {
        self.pics()
            && matches!(self.phase, Phase::Open(_))
            && self.peer_keys_done
            && self.sent_entries
            && self.got_entries
            && !self.sent_pics_done
            && (self.initiator || self.got_pics_done)
    }
}

#[uniffi::export]
impl Ledger {
    /// Start a sync of one group with a peer we connected to.
    pub fn sync_initiator(self: Arc<Self>, gid: String) -> Result<Arc<SyncSession>, DacError> {
        let secret = self.lock().group(&gid)?.row.secret;
        let hs = noise(&secret, true)?;
        Ok(Arc::new(SyncSession { ledger: self, st: Mutex::new(St::new(true, Phase::Handshake(Box::new(hs)), Some(gid))) }))
    }

    /// Answer a peer that connected to us; the group is learned from its first frame.
    pub fn sync_responder(self: Arc<Self>) -> Arc<SyncSession> {
        Arc::new(SyncSession { ledger: self, st: Mutex::new(St::new(false, Phase::AwaitTag, None)) })
    }
}

#[uniffi::export]
impl SyncSession {
    /// Initiator: the frames to send first. Responder: nothing.
    pub fn start(&self) -> Result<Vec<Vec<u8>>, DacError> {
        let mut st = self.st.lock().unwrap();
        if !st.initiator {
            return Ok(vec![]);
        }
        let gid = st.group.clone().unwrap();
        let secret = self.ledger.lock().group(&gid)?.row.secret;
        let mut nonce = [0u8; 16];
        getrandom::fill(&mut nonce).map_err(sync_err)?;
        let mut tag_frame = MAGIC.to_vec();
        tag_frame.extend_from_slice(&nonce);
        tag_frame.extend_from_slice(&tag(&secret, &nonce));
        let Phase::Handshake(hs) = &mut st.phase else { return Err(invalid("already started")) };
        let mut buf = vec![0u8; MAX_FRAME];
        let n = hs.write_message(&[], &mut buf).map_err(sync_err)?;
        Ok(vec![tag_frame, buf[..n].to_vec()])
    }

    /// Feed one received frame; returns frames to send. An Err means: close the link.
    pub fn on_frame(&self, frame: Vec<u8>) -> Result<Vec<Vec<u8>>, DacError> {
        let mut st = self.st.lock().unwrap();
        let mut out = Vec::new();
        match std::mem::replace(&mut st.phase, Phase::Closed) {
            Phase::AwaitTag => {
                if frame.len() != 36 || &frame[..4] != MAGIC {
                    return Err(invalid("not a sync peer"));
                }
                let (nonce, t) = (&frame[4..20], &frame[20..36]);
                let inner = self.ledger.lock();
                let (gid, secret) = inner
                    .groups
                    .values()
                    .find(|g| tag(&g.row.secret, nonce) == t)
                    .map(|g| (g.row.id.clone(), g.row.secret))
                    .ok_or_else(|| invalid("peer's group isn't on this phone"))?;
                drop(inner);
                st.group = Some(gid);
                st.phase = Phase::Handshake(Box::new(noise(&secret, false)?));
            }
            Phase::Handshake(mut hs) => {
                let mut buf = vec![0u8; MAX_FRAME];
                hs.read_message(&frame, &mut buf).map_err(sync_err)?;
                if !st.initiator {
                    let n = hs.write_message(&[], &mut buf).map_err(sync_err)?;
                    out.push(buf[..n].to_vec());
                }
                let mut tr = hs.into_transport_mode().map_err(sync_err)?;
                for m in self.opening(&st)? {
                    out.push(seal(&mut tr, &m)?);
                }
                st.said_pics = st.my_pics.is_some();
                st.phase = Phase::Open(Box::new(tr));
            }
            Phase::Open(mut tr) => {
                let mut buf = vec![0u8; MAX_FRAME];
                let n = tr.read_message(&frame, &mut buf).map_err(sync_err)?;
                let msg: Msg = serde_ipld_dagcbor::from_slice(&buf[..n]).map_err(sync_err)?;
                for m in self.handle(&mut st, msg)? {
                    out.push(seal(&mut tr, &m)?);
                }
                if st.sent_bye && st.got_bye && !st.logged {
                    st.logged = true;
                    let name = st.peer_join_name.clone().map(|n| format!("{n} (joining)")).unwrap_or_else(|| "Another phone".into());
                    let gid = st.group.clone().unwrap();
                    let mut inner = self.ledger.lock();
                    let fp = inner.fingerprint(&gid)?;
                    inner.record_sync(&gid, st.peer_key.as_deref(), &name, st.sent, st.received, "nearby", &fp, &st.peer_fp)?;
                    // the same history on both: whatever is here, that phone has
                    if let Some(k) = st.peer_key.as_deref().filter(|_| fp == st.peer_fp) {
                        let heads = inner.group(&gid)?.replica.heads_all();
                        inner.note_held(&gid, k, heads.iter().map(String::as_str))?;
                    }
                }
                st.phase = if st.sent_bye && st.got_bye { Phase::Closed } else { Phase::Open(tr) };
            }
            Phase::Closed => return Err(invalid("session closed")),
        }
        Ok(out)
    }

    /// This side passes bill photos on, and holds these ([keys]; may be empty). Call before the
    /// Hello goes out: the initiator before `start`, the responder after its first frame.
    pub fn set_photos(&self, keys: Vec<String>) {
        let mut st = self.st.lock().unwrap();
        st.my_pics = Some(keys.into_iter().filter(|k| !k.is_empty() && k.len() <= KEY_MAX).collect());
    }

    /// When it's this side's turn to send photos: the keys the peer already holds. Send what
    /// it lacks with `send_photo`, then `finish_photos`. None: not now (or never).
    pub fn photo_turn(&self) -> Option<Vec<String>> {
        let st = self.st.lock().unwrap();
        st.photo_turn().then(|| st.peer_keys.clone())
    }

    /// Frames carrying one photo to the peer, during this side's turn.
    pub fn send_photo(&self, key: String, data: Vec<u8>) -> Result<Vec<Vec<u8>>, DacError> {
        let mut st = self.st.lock().unwrap();
        if !st.photo_turn() || key.is_empty() || key.len() > KEY_MAX || data.is_empty() || data.len() > PIC_MAX {
            return Ok(vec![]);
        }
        let Phase::Open(tr) = &mut st.phase else { return Ok(vec![]) };
        let total = data.len() as u32;
        let mut out = Vec::new();
        for (i, part) in data.chunks(PIC_CHUNK).enumerate() {
            let m = Msg::Pic { key: key.clone(), at: (i * PIC_CHUNK) as u32, total, data: ByteBuf::from(part.to_vec()) };
            out.push(seal(tr, &m)?);
        }
        Ok(out)
    }

    /// Ends this side's turn: PicsDone, and Bye if that was the last thing outstanding.
    pub fn finish_photos(&self) -> Result<Vec<Vec<u8>>, DacError> {
        let mut st = self.st.lock().unwrap();
        if !st.photo_turn() {
            return Ok(vec![]);
        }
        st.sent_pics_done = true;
        let mut msgs = vec![Msg::PicsDone];
        if st.ready_for_bye() {
            st.sent_bye = true;
            let gid = st.group.clone().unwrap();
            msgs.push(self.bye(&gid)?);
        }
        let Phase::Open(tr) = &mut st.phase else { return Ok(vec![]) };
        msgs.iter().map(|m| seal(tr, m)).collect()
    }

    /// The photos that arrived since the last call, whole.
    pub fn take_photos(&self) -> Vec<PhotoFile> {
        std::mem::take(&mut self.st.lock().unwrap().arrived)
    }

    /// True once both sides said Bye: flush and close the link.
    pub fn is_done(&self) -> bool {
        let st = self.st.lock().unwrap();
        st.sent_bye && st.got_bye
    }

    pub fn summary(&self) -> SyncSummary {
        let st = self.st.lock().unwrap();
        let (name, peer) = match st.group.as_ref() {
            Some(gid) => {
                let inner = self.ledger.lock();
                match inner.group(gid) {
                    Ok(g) => (
                        Some(g.row.name.clone()),
                        st.peer_key.as_ref().and_then(|k| g.replica.member_keys().get(k).cloned()).or(st.peer_join_name.clone()),
                    ),
                    Err(_) => (None, None),
                }
            }
            None => (None, None),
        };
        SyncSummary { group_id: st.group.clone(), peer_name: peer, group_name: name, sent: st.sent, received: st.received, done: st.sent_bye && st.got_bye }
    }
}

fn seal(tr: &mut snow::TransportState, m: &Msg) -> Result<Vec<u8>, DacError> {
    let plain = serde_ipld_dagcbor::to_vec(m).map_err(sync_err)?;
    let mut buf = vec![0u8; plain.len() + 16];
    let n = tr.write_message(&plain, &mut buf).map_err(sync_err)?;
    buf.truncate(n);
    Ok(buf)
}

impl SyncSession {
    /// Hello (with a join request if we're not a member yet) and our ids, chunked.
    fn opening(&self, st: &St) -> Result<Vec<Msg>, DacError> {
        let inner = self.ledger.lock();
        let g = inner.group(st.group.as_ref().unwrap())?;
        let join = (!g.replica.member_keys().contains_key(&g.pk)).then(|| JoinAsk { name: g.row.my_name.clone(), key: g.pk.clone() });
        let ids: Vec<ByteBuf> = g.replica.store_ids().iter().filter_map(|i| hex::decode(i).ok()).map(ByteBuf::from).collect();
        let mut out = vec![Msg::Hello { v: PROTO, join, who: Some(g.pk.clone()), pics: st.my_pics.is_some() }];
        let mut chunks: Vec<Vec<ByteBuf>> = ids.chunks(IDS_PER_HAVE).map(|c| c.to_vec()).collect();
        if chunks.is_empty() {
            chunks.push(vec![]);
        }
        let k = chunks.len();
        for (i, c) in chunks.into_iter().enumerate() {
            out.push(Msg::Have { ids: c, last: i + 1 == k });
        }
        Ok(out)
    }

    fn handle(&self, st: &mut St, msg: Msg) -> Result<Vec<Msg>, DacError> {
        let gid = st.group.clone().unwrap();
        let mut out = Vec::new();
        match msg {
            Msg::Hello { v, join, who, pics } => {
                if v != PROTO {
                    return Err(invalid(format!("peer speaks sync v{v}, we speak v{PROTO}; update the app")));
                }
                st.peer_key = who.filter(|k| is_key(k));
                if let Some(j) = join {
                    st.peer_join_name = Some(j.name.clone());
                    self.ledger.lock().record_join(&gid, &j.name, &j.key)?;
                }
                st.peer_pics = pics;
                if let Some(mine) = st.my_pics.clone().filter(|_| pics && st.said_pics) {
                    let mut chunks: Vec<Vec<String>> = mine.chunks(KEYS_PER_PICS).map(|c| c.to_vec()).collect();
                    if chunks.is_empty() {
                        chunks.push(vec![]);
                    }
                    let k = chunks.len();
                    for (i, keys) in chunks.into_iter().enumerate() {
                        out.push(Msg::Pics { keys, last: i + 1 == k });
                    }
                }
            }
            Msg::Pics { keys, last } => {
                if !st.pics() || st.peer_keys_done {
                    return Err(invalid("unexpected Pics"));
                }
                st.peer_keys.extend(keys.into_iter().filter(|k| k.len() <= KEY_MAX));
                st.peer_keys_done = last;
            }
            Msg::Pic { key, at, total, data } => {
                let (at, total) = (at as usize, total as usize);
                if !st.pics() || key.is_empty() || key.len() > KEY_MAX || total == 0 || total > PIC_MAX || st.pic_bytes + data.len() > PICS_MAX {
                    return Err(invalid("unexpected photo"));
                }
                st.pic_bytes += data.len();
                let buf = st.incoming.entry(key.clone()).or_default();
                if at != buf.len() || at + data.len() > total {
                    return Err(invalid("photo out of order"));
                }
                buf.extend_from_slice(&data);
                if buf.len() == total {
                    let data = st.incoming.remove(&key).unwrap_or_default();
                    st.arrived.push(PhotoFile { key, data });
                }
            }
            Msg::PicsDone => {
                if !st.pics() {
                    return Err(invalid("unexpected PicsDone"));
                }
                st.got_pics_done = true;
                st.incoming.clear();
            }
            Msg::Have { ids, last } => {
                if st.got_have {
                    return Err(invalid("unexpected Have"));
                }
                st.peer_ids.extend(ids.into_iter().map(|b| b.into_vec()));
                if last {
                    st.got_have = true;
                    out.extend(self.entries_for_peer(st)?);
                    st.sent_entries = true;
                }
            }
            Msg::Entries { items, last } => {
                let items: Vec<(Vec<u8>, Vec<u8>)> = items.into_iter().map(|(b, s)| (b.into_vec(), s.into_vec())).collect();
                st.received += self.ledger.lock().receive_wire(&gid, &items)?;
                if last {
                    st.got_entries = true;
                }
            }
            Msg::Bye { fp, pay } => {
                self.ledger.lock().take_pay_ids(&gid, &pay)?;
                st.got_bye = true;
                st.peer_fp = fp;
            }
        }
        if st.ready_for_bye() {
            st.sent_bye = true;
            out.push(self.bye(&gid)?);
        }
        Ok(out)
    }

    fn bye(&self, gid: &str) -> Result<Msg, DacError> {
        let inner = self.ledger.lock();
        Ok(Msg::Bye { fp: inner.fingerprint(gid)?, pay: inner.pay_ids_to_send(gid)? })
    }

    /// Everything we hold that the peer didn't list, parents first, in frame-sized batches.
    fn entries_for_peer(&self, st: &mut St) -> Result<Vec<Msg>, DacError> {
        let inner = self.ledger.lock();
        let g = inner.group(st.group.as_ref().unwrap())?;
        let mut batches: Vec<Vec<(ByteBuf, ByteBuf)>> = vec![vec![]];
        let mut size = 0;
        for env in g.replica.envelopes() {
            if hex::decode(&env.id).is_ok_and(|id| st.peer_ids.contains(&id)) {
                continue;
            }
            let (body, sig) = crate::store::to_wire(env);
            let n = body.len() + sig.len() + 16;
            if size + n > BUDGET && !batches.last().unwrap().is_empty() {
                batches.push(vec![]);
                size = 0;
            }
            size += n;
            st.sent += 1;
            batches.last_mut().unwrap().push((ByteBuf::from(body), ByteBuf::from(sig)));
        }
        let k = batches.len();
        Ok(batches.into_iter().enumerate().map(|(i, items)| Msg::Entries { items, last: i + 1 == k }).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The messages as phones from before photos knew them.
    #[derive(Serialize, Deserialize)]
    enum OldMsg {
        Hello { v: u32, join: Option<JoinAsk>, #[serde(default)] who: Option<String> },
        Have { ids: Vec<ByteBuf>, last: bool },
        Bye { fp: String },
    }

    #[test]
    fn hellos_read_both_ways_between_old_and_new_phones() {
        let new = serde_ipld_dagcbor::to_vec(&Msg::Hello { v: PROTO, join: None, who: Some("k".into()), pics: true }).unwrap();
        let Ok(OldMsg::Hello { v, who, .. }) = serde_ipld_dagcbor::from_slice::<OldMsg>(&new) else { panic!("old phone can't read the new Hello") };
        assert_eq!((v, who.as_deref()), (PROTO, Some("k")));
        let old = serde_ipld_dagcbor::to_vec(&OldMsg::Hello { v: PROTO, join: None, who: None }).unwrap();
        let Ok(Msg::Hello { pics, .. }) = serde_ipld_dagcbor::from_slice::<Msg>(&old) else { panic!("new phone can't read the old Hello") };
        assert!(!pics);
        // ... and the Bye, with payment ids in it and without
        let p = PayId { who: ByteBuf::from(vec![1; 32]), id: "asha@okbank".into(), at: 1, sig: ByteBuf::from(vec![2; 64]) };
        let new = serde_ipld_dagcbor::to_vec(&Msg::Bye { fp: "f".into(), pay: vec![p] }).unwrap();
        assert!(matches!(serde_ipld_dagcbor::from_slice::<OldMsg>(&new), Ok(OldMsg::Bye { fp }) if fp == "f"));
        let old = serde_ipld_dagcbor::to_vec(&OldMsg::Bye { fp: "f".into() }).unwrap();
        assert!(matches!(serde_ipld_dagcbor::from_slice::<Msg>(&old), Ok(Msg::Bye { pay, .. }) if pay.is_empty()));
        let _ = OldMsg::Have { ids: vec![], last: true };
    }
}

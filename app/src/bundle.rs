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
//! The same bytes travel as text ("DACU1:" + base64url): pasteable in any chat, or split
//! across an animated QR code by the app, so no file or network is needed at all.

use crate::ledger::{invalid, DacError, Ledger};
use crate::sync::{tag, JoinAsk};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::ChaCha20Poly1305;
use serde::{Deserialize, Serialize};
use serde_bytes::ByteBuf;
use sha2::{Digest, Sha256};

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
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImportSummary {
    pub group_id: String,
    pub group_name: String,
    pub from_name: String,
    pub received: u32,
    /// After importing, this phone holds exactly what the file's writer held and has no join
    /// request to send: nothing of ours is missing from the file, so no need to write it back.
    pub same: bool,
    /// The file carried a join request (only the creator's phone keeps those).
    pub asked: bool,
}

fn cipher(secret: &[u8; 32]) -> ChaCha20Poly1305 {
    let key: [u8; 32] = Sha256::new().chain_update(b"dac/bundle/v1").chain_update(secret).finalize().into();
    ChaCha20Poly1305::new(&key.into())
}

#[uniffi::export]
impl Ledger {
    /// An encrypted file with every entry of the group, to send over any messenger.
    pub fn export_updates(&self, gid: String) -> Result<Vec<u8>, DacError> {
        let inner = self.lock();
        let fp = inner.fingerprint(&gid)?;
        let g = inner.group(&gid)?;
        let is_member = g.replica.member_keys().contains_key(&g.pk);
        let bundle = Bundle {
            who: g.pk.clone(),
            name: g.row.my_name.clone(),
            join: (!is_member).then(|| JoinAsk { name: g.row.my_name.clone(), key: g.pk.clone() }),
            fp,
            entries: g
                .replica
                .envelopes()
                .into_iter()
                .map(|e| {
                    let (b, s) = crate::store::to_wire(e);
                    (ByteBuf::from(b), ByteBuf::from(s))
                })
                .collect(),
        };
        let cbor = serde_ipld_dagcbor::to_vec(&bundle).map_err(|e| invalid(e.to_string()))?;
        // Entries are mostly repeated hex keys and ids: compresses several-fold.
        let plain = miniz_oxide::deflate::compress_to_vec(&cbor, 9);
        let mut nonce = [0u8; 12];
        getrandom::fill(&mut nonce).map_err(|e| invalid(e.to_string()))?;
        let mut out = MAGIC.to_vec();
        out.extend_from_slice(&nonce);
        out.extend_from_slice(&tag(&g.row.secret, &nonce));
        let sealed = cipher(&g.row.secret)
            .encrypt(&nonce.into(), Payload { msg: &plain, aad: &out })
            .map_err(|_| invalid("couldn't encrypt"))?;
        out.extend_from_slice(&sealed);
        Ok(out)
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
}

impl Ledger {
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
        let items: Vec<(Vec<u8>, Vec<u8>)> = b.entries.into_iter().map(|(x, y)| (x.into_vec(), y.into_vec())).collect();
        let received = inner.receive_wire(&gid, &items)?;
        let who = (b.who.len() == 64).then_some(b.who.as_str());
        let fp = inner.fingerprint(&gid)?;
        // Our own last write read back (a shared cloud file) isn't a sync with anyone.
        let mine = who.is_some_and(|k| k == inner.group(&gid).map(|g| g.pk.as_str()).unwrap_or(""));
        if !mine {
            inner.record_sync(&gid, who, &b.name, 0, received, via, &fp, &b.fp)?;
        }
        let g = inner.group(&gid)?;
        let from_name = who.and_then(|k| g.replica.member_keys().get(k).cloned()).unwrap_or(b.name);
        // A phone waiting to be let in always has something to say: its join request.
        let same = !fp.is_empty() && fp == b.fp && g.replica.member_keys().contains_key(&g.pk);
        Ok(ImportSummary { group_id: gid, group_name: g.row.name.clone(), from_name, received, same, asked })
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

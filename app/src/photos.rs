//! Bill photos, shared with the group. They aren't ledger entries (nothing signs them and the
//! replica never sees them): a photo is a JPEG the app keeps beside an expense, passed on as
//! is. Two ways out of the phone, both readable only by members:
//! - nearby: inside the sync session, after the entries (see `sync.rs`);
//! - cloud: a sealed section after the updates file in the group's cloud file.
//!
//! Sealed layout: "DACP1" | nonce (12) | ChaCha20-Poly1305(key = sha256("dac/photos/v1" ||
//! secret), aad = the 17-byte header) of the CBOR list of (key, bytes). The key names the
//! expense, the version and the page (the app's business; see ReceiptPhotos.kt).

use crate::ledger::{invalid, DacError, Ledger};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::ChaCha20Poly1305;
use serde_bytes::ByteBuf;
use sha2::{Digest, Sha256};

const MAGIC: &[u8; 5] = b"DACP1";
const HEADER: usize = 5 + 12;
/// Most a sealed section may hold once opened, so a hostile file can't exhaust memory.
const MAX_PLAIN: usize = 48 * 1024 * 1024;
/// Longest photo key.
pub(crate) const KEY_MAX: usize = 160;

#[derive(Debug, Clone, uniffi::Record)]
pub struct PhotoFile {
    pub key: String,
    pub data: Vec<u8>,
}

fn cipher(secret: &[u8; 32]) -> ChaCha20Poly1305 {
    let key: [u8; 32] = Sha256::new().chain_update(b"dac/photos/v1").chain_update(secret).finalize().into();
    ChaCha20Poly1305::new(&key.into())
}

#[uniffi::export]
impl Ledger {
    /// The group's expenses that still stand (not voided): the ones whose bill photos travel.
    pub fn photo_objects(&self, gid: String) -> Result<Vec<String>, DacError> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let mut out = Vec::new();
        for (obj, heads) in g.replica.object_heads() {
            let hist = g.replica.object_history(&obj);
            let Some(first) = hist.first() else { continue };
            let voided = heads.iter().all(|h| h.entry.kind.starts_with("VOID"));
            if first.entry.kind == "EXPENSE" && !voided {
                out.push(obj);
            }
        }
        Ok(out)
    }

    /// [photos] sealed with the group secret, for the group's cloud file.
    pub fn seal_photos(&self, gid: String, photos: Vec<PhotoFile>) -> Result<Vec<u8>, DacError> {
        let secret = self.lock().group(&gid)?.row.secret;
        let list: Vec<(String, ByteBuf)> = photos.into_iter().map(|p| (p.key, ByteBuf::from(p.data))).collect();
        let plain = serde_ipld_dagcbor::to_vec(&list).map_err(|e| invalid(e.to_string()))?;
        let mut nonce = [0u8; 12];
        getrandom::fill(&mut nonce).map_err(|e| invalid(e.to_string()))?;
        let mut out = MAGIC.to_vec();
        out.extend_from_slice(&nonce);
        let sealed = cipher(&secret)
            .encrypt(&nonce.into(), Payload { msg: &plain, aad: &out })
            .map_err(|_| invalid("couldn't encrypt"))?;
        out.extend_from_slice(&sealed);
        Ok(out)
    }

    /// The photos in a sealed section; empty if it isn't one, isn't this group's, or was damaged.
    pub fn open_photos(&self, gid: String, data: Vec<u8>) -> Vec<PhotoFile> {
        if data.len() < HEADER + 16 || &data[..5] != MAGIC || data.len() > MAX_PLAIN + HEADER + 16 {
            return vec![];
        }
        let Ok(secret) = self.lock().group(&gid).map(|g| g.row.secret) else { return vec![] };
        let (header, sealed) = data.split_at(HEADER);
        let nonce: [u8; 12] = header[5..17].try_into().unwrap();
        let Ok(plain) = cipher(&secret).decrypt(&nonce.into(), Payload { msg: sealed, aad: header }) else { return vec![] };
        let Ok(list) = serde_ipld_dagcbor::from_slice::<Vec<(String, ByteBuf)>>(&plain) else { return vec![] };
        list.into_iter()
            .filter(|(k, _)| !k.is_empty() && k.len() <= KEY_MAX)
            .map(|(key, b)| PhotoFile { key, data: b.into_vec() })
            .collect()
    }
}

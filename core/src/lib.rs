//! Core ledger entry types: canonical encoding, hashing, signing.
//! Must byte-for-byte match sim/ledger_sim.py (cbor2, canonical=True)
//! and its test vectors (vectors.json), which is the source of truth for the protocol.

use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use serde::{Deserialize, Serialize};
use serde_json::Value as JsonValue;
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;

pub mod replica;
pub use replica::{Envelope, ReceiveResult, Replica, State};

/// The 8 signed fields, in the simulator's FIELDS order. Field order in the
/// struct doesn't matter for the hash (canonical CBOR sorts map keys), but it
/// must match for anyone reading this code against the Python.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Entry {
    pub group: String,
    pub author: String,
    pub seen: Vec<String>,
    pub prev: Vec<String>,
    #[serde(rename = "type")]
    pub kind: String,
    pub obj: String,
    pub data: BTreeMap<String, JsonValue>,
    pub time: i64,
}

/// A sync checkpoint ("ACK"): group, author, heads. Lives outside the
/// history; never affects balances.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Checkpoint {
    pub group: String,
    pub author: String,
    pub heads: Vec<String>,
}

#[derive(Debug)]
pub enum CoreError {
    Encode(String),
    BadHex,
    BadSignature,
}

impl std::fmt::Display for CoreError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{:?}", self)
    }
}
impl std::error::Error for CoreError {}

/// Canonical CBOR bytes of any serializable value (dag-cbor: map keys sorted
/// length-first then lexicographically, matching cbor2's canonical=True for
/// the short text keys this protocol uses).
pub fn canon<T: Serialize>(v: &T) -> Result<Vec<u8>, CoreError> {
    serde_ipld_dagcbor::to_vec(v).map_err(|e| CoreError::Encode(e.to_string()))
}

/// sha256(canonical CBOR), as lowercase hex — the simulator's `h(x)`.
pub fn h<T: Serialize>(v: &T) -> Result<String, CoreError> {
    let bytes = canon(v)?;
    let mut hasher = Sha256::new();
    hasher.update(&bytes);
    Ok(hex::encode(hasher.finalize()))
}

/// The entry id: sha256 of the canonical CBOR of the 8 signed fields.
pub fn entry_id(e: &Entry) -> Result<String, CoreError> {
    h(e)
}

pub fn checkpoint_id(c: &Checkpoint) -> Result<String, CoreError> {
    h(c)
}

fn from_hex32(s: &str) -> Result<[u8; 32], CoreError> {
    let bytes = hex::decode(s).map_err(|_| CoreError::BadHex)?;
    bytes.try_into().map_err(|_| CoreError::BadHex)
}

/// Sign a message (hex-encoded sha256 id) with a device's private key.
/// Mirrors Device.sign: sk.sign(bytes.fromhex(id)).hex()
pub fn sign(signing_key: &SigningKey, id_hex: &str) -> Result<String, CoreError> {
    let msg = hex::decode(id_hex).map_err(|_| CoreError::BadHex)?;
    let sig: Signature = signing_key.sign(&msg);
    Ok(hex::encode(sig.to_bytes()))
}

/// Verify a signature over a hex id, given a hex-encoded Ed25519 public key.
pub fn verify(pk_hex: &str, id_hex: &str, sig_hex: &str) -> Result<bool, CoreError> {
    let pk_bytes = from_hex32(pk_hex)?;
    let vk = VerifyingKey::from_bytes(&pk_bytes).map_err(|_| CoreError::BadSignature)?;
    let msg = hex::decode(id_hex).map_err(|_| CoreError::BadHex)?;
    let sig_bytes = hex::decode(sig_hex).map_err(|_| CoreError::BadHex)?;
    let sig_arr: [u8; 64] = sig_bytes.try_into().map_err(|_| CoreError::BadSignature)?;
    let sig = Signature::from_bytes(&sig_arr);
    Ok(vk.verify(&msg, &sig).is_ok())
}

/// Derive a device's signing key the same way the simulator does:
/// seed = sha256("seed-" + name) (or an explicit seed string), used as the
/// Ed25519 private key bytes directly.
pub fn device_key_from_seed(seed: &str) -> SigningKey {
    let mut hasher = Sha256::new();
    hasher.update(seed.as_bytes());
    let digest = hasher.finalize();
    let bytes: [u8; 32] = digest.into();
    SigningKey::from_bytes(&bytes)
}

pub fn device_key_for_name(name: &str) -> SigningKey {
    device_key_from_seed(&format!("seed-{name}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_key_matches_known_pubkey() {
        // From vectors.json: asha's public key.
        let sk = device_key_for_name("asha");
        let vk = sk.verifying_key();
        assert_eq!(
            hex::encode(vk.to_bytes()),
            "f1a5642602c3b5c05b2716f9f3309f039833cc53694b7e3d1d51ea52698033ef"
        );
    }
}

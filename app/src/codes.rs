//! QR payloads. These are app-level (not ledger entries): an invite carries what a new
//! member needs to build a Replica for the group plus the group's sync secret; a member
//! card carries the joiner's name and fresh device key back to the creator for ADD_MEMBER.

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use serde::{Deserialize, Serialize};
use serde_bytes::ByteBuf;

const INVITE: &str = "DAC1:";
const CARD: &str = "DACM1:";

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Invite {
    /// Display name suggested by the creator; local metadata, not in the ledger.
    pub name: String,
    pub creator: String,
    pub creator_name: String,
    /// 32 bytes; keys sync sessions (Noise PSK) and discovery tags for this group.
    pub secret: ByteBuf,
    /// The group's display currency (older invites have none: INR).
    #[serde(default)]
    pub currency: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MemberCard {
    pub group: String,
    pub name: String,
    pub key: String,
}

fn encode<T: Serialize>(prefix: &str, v: &T) -> String {
    format!("{prefix}{}", URL_SAFE_NO_PAD.encode(serde_ipld_dagcbor::to_vec(v).expect("encode code")))
}

fn decode<T: for<'de> Deserialize<'de>>(prefix: &str, s: &str) -> Option<T> {
    let body = s.trim().strip_prefix(prefix)?;
    serde_ipld_dagcbor::from_slice(&URL_SAFE_NO_PAD.decode(body).ok()?).ok()
}

impl Invite {
    pub fn encode(&self) -> String {
        encode(INVITE, self)
    }
    pub fn decode(s: &str) -> Option<Self> {
        decode(INVITE, s).filter(|i: &Invite| i.secret.len() == 32 && i.creator.len() == 64)
    }
}

impl MemberCard {
    pub fn encode(&self) -> String {
        encode(CARD, self)
    }
    pub fn decode(s: &str) -> Option<Self> {
        decode(CARD, s)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invite_round_trips_and_rejects_junk() {
        let inv = Invite { name: "Goa ☀".into(), creator: "ab".repeat(32), creator_name: "asha".into(), secret: ByteBuf::from(vec![7u8; 32]), currency: Some("EUR".into()) };
        let s = inv.encode();
        assert!(s.starts_with("DAC1:") && s.len() < 300, "{s}");
        assert_eq!(Invite::decode(&s), Some(inv));
        assert_eq!(Invite::decode("DAC1:!!"), None);
        assert_eq!(Invite::decode(&s[..s.len() - 9]), None, "cut short");
        assert_eq!(Invite::decode("https://example.com"), None);
        assert_eq!(MemberCard::decode(&s), None, "an invite is not a member card");
    }
}

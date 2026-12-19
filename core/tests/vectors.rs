//! Cross-checks ledger-core against sim/vectors.json, produced by
//! the Python simulator (ledger_sim.py --vectors). If this passes, the Rust
//! core encodes, hashes and signs identically to the reference simulator.

use ledger_core::{canon, checkpoint_id, entry_id, verify, Checkpoint, Entry};
use serde_json::Value;
use std::collections::BTreeMap;
use std::fs;

fn load_vectors() -> Value {
    let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../sim/vectors.json");
    let raw = fs::read_to_string(path).expect("read vectors.json");
    serde_json::from_str(&raw).expect("parse vectors.json")
}

fn str_vec(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap()
        .iter()
        .map(|x| x.as_str().unwrap().to_string())
        .collect()
}

#[test]
fn entries_and_checkpoints_match_simulator_vectors() {
    let doc = load_vectors();
    let vectors = doc["vectors"].as_array().expect("vectors array");
    assert!(!vectors.is_empty(), "vectors.json has no vectors");

    let mut checked_entry = false;
    let mut checked_checkpoint = false;

    for v in vectors {
        let kind = v["kind"].as_str().unwrap();
        let expected_hex = v["cbor_hex"].as_str().unwrap();
        let expected_id = v["id"].as_str().unwrap();
        let expected_sig = v["sig"].as_str().unwrap();
        let fields = &v["fields"];

        let (bytes, id, author) = if kind == "entry" {
            let data: BTreeMap<String, Value> = fields["data"]
                .as_object()
                .unwrap()
                .iter()
                .map(|(k, v)| (k.clone(), v.clone()))
                .collect();
            let e = Entry {
                group: fields["group"].as_str().unwrap().to_string(),
                author: fields["author"].as_str().unwrap().to_string(),
                seen: str_vec(&fields["seen"]),
                prev: str_vec(&fields["prev"]),
                kind: fields["type"].as_str().unwrap().to_string(),
                obj: fields["obj"].as_str().unwrap().to_string(),
                data,
                time: fields["time"].as_i64().unwrap(),
            };
            let bytes = canon(&e).expect("encode entry");
            let id = entry_id(&e).expect("hash entry");
            checked_entry = true;
            (bytes, id, e.author.clone())
        } else if kind == "checkpoint" {
            let c = Checkpoint {
                group: fields["group"].as_str().unwrap().to_string(),
                author: fields["author"].as_str().unwrap().to_string(),
                heads: str_vec(&fields["heads"]),
            };
            let bytes = canon(&c).expect("encode checkpoint");
            let id = checkpoint_id(&c).expect("hash checkpoint");
            checked_checkpoint = true;
            (bytes, id, c.author.clone())
        } else {
            panic!("unknown vector kind {kind}");
        };

        assert_eq!(hex::encode(&bytes), expected_hex, "cbor_hex mismatch for {kind}");
        assert_eq!(id, expected_id, "id mismatch for {kind}");

        let sig_ok = verify(&author, &id, expected_sig).expect("verify");
        assert!(sig_ok, "signature from vectors.json does not verify for {kind}");
    }

    assert!(checked_entry, "no entry vectors were exercised");
    assert!(checked_checkpoint, "no checkpoint vectors were exercised");
}

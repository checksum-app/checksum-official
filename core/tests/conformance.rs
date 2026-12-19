//! Replays sim/traces.json (written by sim/traces.py from ledger_sim.py): every receive()
//! the simulator made in its scenarios and random runs, with the result it got, plus each
//! replica's final balances. The Rust replica must reproduce all of it exactly.
//! Regenerate the file whenever ledger_sim.py changes: `python traces.py`.

use ledger_core::replica::{Envelope, ReceiveResult, Replica};
use ledger_core::Entry;
use serde_json::Value;
use std::collections::BTreeMap;

fn load() -> Value {
    // DAC_TRACES points the same replay at a generated shard, so a long fuzzing campaign
    // can push far more traces through this test than the checked-in file holds.
    let path = std::env::var("DAC_TRACES")
        .unwrap_or_else(|_| concat!(env!("CARGO_MANIFEST_DIR"), "/../sim/traces.json").to_string());
    serde_json::from_str(&std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("read {path}: {e}"))).expect("parse traces")
}

/// None when the JSON can't even be represented as an Entry (wrong field types); the
/// simulator must have rejected such an entry.
fn envelope(v: &Value) -> Option<Envelope> {
    let entry: Entry = serde_json::from_value(v.clone()).ok()?;
    Some(Envelope { entry, id: v["id"].as_str()?.to_string(), sig: v["sig"].as_str()?.to_string() })
}

fn result_name(r: &ReceiveResult) -> &'static str {
    match r {
        ReceiveResult::Stored => "stored",
        ReceiveResult::Known => "known",
        ReceiveResult::Waiting => "waiting",
        ReceiveResult::Rejected => "rejected",
    }
}

#[test]
fn rust_replica_reproduces_every_simulator_receive_and_state() {
    let doc = load();
    let entries: Vec<&Value> = doc["entries"].as_array().unwrap().iter().collect();
    let specs = doc["replicas"].as_array().unwrap();
    let mut replicas: Vec<Option<Replica>> = specs.iter().map(|_| None).collect();

    for (n, ev) in doc["events"].as_array().unwrap().iter().enumerate() {
        let (tid, ei, want) = (ev[0].as_u64().unwrap() as usize, ev[1].as_u64().unwrap() as usize, ev[2].as_str().unwrap());
        let spec = &specs[tid];
        let r = replicas[tid].get_or_insert_with(|| {
            Replica::new(spec["creator"].as_str().unwrap(), spec["creator_name"].as_str().unwrap(), spec["group"].as_str().unwrap())
        });
        let got = match envelope(entries[ei]) {
            Some(env) => result_name(&r.receive(env)),
            None => "rejected",
        };
        assert_eq!(
            got, want,
            "event {n} (case {}, replica {tid}): entry {} type {} obj {}",
            spec["case"], entries[ei]["id"], entries[ei]["type"], entries[ei]["obj"]
        );
    }

    for (tid, spec) in specs.iter().enumerate() {
        let Some(r) = &replicas[tid] else { continue };
        let s = r.state();
        let net: BTreeMap<String, i64> = serde_json::from_value(spec["net"].clone()).unwrap();
        let conflicts: Vec<String> = serde_json::from_value(spec["conflicts"].clone()).unwrap();
        let duplicates: Vec<[String; 2]> = serde_json::from_value(spec["duplicates"].clone()).unwrap();
        assert_eq!((s.net, s.conflicts, s.duplicates), (net, conflicts, duplicates), "final state, case {}, replica {tid}", spec["case"]);
    }
}

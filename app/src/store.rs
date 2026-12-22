//! SQLite persistence. Only entries the Replica *stored* are written, in the order it
//! stored them (parents first), so replaying by `seq` rebuilds the same replica without
//! anything queueing. The body is the canonical CBOR of the 8 signed fields; the id is
//! recomputed on load, never trusted from disk.

use crate::payid::PayId;
use ledger_core::replica::Envelope;
use ledger_core::{canon, entry_id, Entry};
use rusqlite::{params, Connection, OptionalExtension};
use serde_bytes::ByteBuf;
use std::collections::HashMap;

pub struct GroupRow {
    pub id: String,
    pub name: String,
    pub creator_pk: String,
    pub creator_name: String,
    pub my_name: String,
    pub my_seed: [u8; 32],
    pub secret: [u8; 32],
    pub created_ms: i64,
    /// Hidden from the main list; data kept and still synced.
    pub archived: bool,
    /// ISO 4217 code the group's amounts are shown in (amounts are minor units).
    pub currency: String,
    /// When this phone pinned the group to the top of its list (0 = not pinned). Local only.
    pub pinned_ms: i64,
    /// The group's latest activity as this phone saw it: the newest entry's own time, but
    /// never later than when it arrived here (so a peer's clock can't keep a group on top).
    /// Orders the group list; 0 = not worked out yet (a group from before v6).
    pub active_ms: i64,
}

pub struct JoinRow {
    pub key: String,
    pub name: String,
    pub at_ms: i64,
}

pub struct SyncRow {
    pub peer: String,
    pub name: String,
    pub at_ms: i64,
    pub sent: i64,
    pub received: i64,
    pub via: String,
    /// This phone's data fingerprint right after the sync, and the peer's as it reported
    /// it. Equal = the two phones held exactly the same history at that moment.
    pub fp: String,
    pub peer_fp: String,
}

pub struct Store {
    conn: Connection,
}

/// Envelope -> (canonical CBOR body, raw 64-byte signature).
pub fn to_wire(env: &Envelope) -> (Vec<u8>, Vec<u8>) {
    (canon(&env.entry).expect("encode entry"), hex::decode(&env.sig).unwrap_or_default())
}

/// The inverse; None for anything that doesn't decode as an Entry. The replica still
/// does every real check (shape, id, signature, permissions).
pub fn from_wire(body: &[u8], sig: &[u8]) -> Option<Envelope> {
    let entry: Entry = serde_ipld_dagcbor::from_slice(body).ok()?;
    let id = entry_id(&entry).ok()?;
    Some(Envelope { entry, id, sig: hex::encode(sig) })
}

impl Store {
    pub fn open(path: &str) -> rusqlite::Result<Self> {
        let conn = if path == ":memory:" { Connection::open_in_memory()? } else { Connection::open(path)? };
        // Nothing else ever has this file open. Saying so (before the journal mode: it counts from
        // the first look at the file) keeps the index of the journal in memory. Otherwise it's a file
        // of its own, made on opening, and with the phone's storage full the app couldn't open even
        // to read what's there.
        conn.pragma_update(None, "locking_mode", "EXCLUSIVE")?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "foreign_keys", true)?;
        let s = Store { conn };
        s.migrate()?;
        Ok(s)
    }

    /// Each step runs whole or not at all: stopped halfway (the phone died), it would otherwise
    /// try to add what's already there on every start after, and the app would never open.
    fn migrate(&self) -> rusqlite::Result<()> {
        let v: i64 = self.conn.pragma_query_value(None, "user_version", |r| r.get(0))?;
        if v < 1 {
            self.conn.execute_batch(
                "BEGIN;
                 CREATE TABLE groups(
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, creator_pk TEXT NOT NULL,
                    creator_name TEXT NOT NULL, my_name TEXT NOT NULL, my_seed BLOB NOT NULL,
                    secret BLOB NOT NULL, created_ms INTEGER NOT NULL);
                 CREATE TABLE entries(
                    seq INTEGER PRIMARY KEY AUTOINCREMENT,
                    group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                    id TEXT NOT NULL, body BLOB NOT NULL, sig BLOB NOT NULL,
                    UNIQUE(group_id, id));
                 CREATE TABLE join_requests(
                    group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                    key TEXT NOT NULL, name TEXT NOT NULL, at_ms INTEGER NOT NULL,
                    PRIMARY KEY(group_id, key));
                 PRAGMA user_version = 1;
                 COMMIT;",
            )?;
        }
        if v < 2 {
            // Latest sync with each peer (a device key), for "last synced with Bala, 2 min ago".
            self.conn.execute_batch(
                "BEGIN;
                 CREATE TABLE sync_log(
                    group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                    peer TEXT NOT NULL, name TEXT NOT NULL, at_ms INTEGER NOT NULL,
                    sent INTEGER NOT NULL, received INTEGER NOT NULL, via TEXT NOT NULL,
                    PRIMARY KEY(group_id, peer));
                 PRAGMA user_version = 2;
                 COMMIT;",
            )?;
        }
        if v < 3 {
            self.conn.execute_batch(
                "BEGIN;
                 ALTER TABLE sync_log ADD COLUMN fp TEXT NOT NULL DEFAULT '';
                 ALTER TABLE sync_log ADD COLUMN peer_fp TEXT NOT NULL DEFAULT '';
                 PRAGMA user_version = 3;
                 COMMIT;",
            )?;
        }
        if v < 4 {
            self.conn.execute_batch(
                "BEGIN;
                 ALTER TABLE groups ADD COLUMN archived INTEGER NOT NULL DEFAULT 0;
                 ALTER TABLE groups ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR';
                 PRAGMA user_version = 4;
                 COMMIT;",
            )?;
        }
        if v < 5 {
            // a deleted group's key and name, so rejoining it makes you yourself again
            self.conn.execute_batch(
                "BEGIN;
                 CREATE TABLE kept_keys(group_id TEXT PRIMARY KEY, my_name TEXT NOT NULL, my_seed BLOB NOT NULL);
                 PRAGMA user_version = 5;
                 COMMIT;",
            )?;
        }
        if v < 6 {
            self.conn.execute_batch(
                "BEGIN;
                 ALTER TABLE groups ADD COLUMN pinned_ms INTEGER NOT NULL DEFAULT 0;
                 ALTER TABLE groups ADD COLUMN active_ms INTEGER NOT NULL DEFAULT 0;
                 PRAGMA user_version = 6;
                 COMMIT;",
            )?;
        }
        if v < 7 {
            // whether the group had let this phone in under that name when it was deleted
            self.conn.execute_batch(
                "BEGIN;
                 ALTER TABLE kept_keys ADD COLUMN member INTEGER NOT NULL DEFAULT 1;
                 PRAGMA user_version = 7;
                 COMMIT;",
            )?;
        }
        if v < 8 {
            // a join request the creator turned down: kept, as the phone that sent it repeats it
            self.conn.execute_batch(
                "BEGIN;
                 ALTER TABLE join_requests ADD COLUMN dismissed INTEGER NOT NULL DEFAULT 0;
                 PRAGMA user_version = 8;
                 COMMIT;",
            )?;
        }
        if v < 9 {
            // the newest entries each other phone is known to hold (which means everything before
            // them too), for "who has this" on each item
            self.conn.execute_batch(
                "BEGIN;
                 CREATE TABLE peer_heads(
                    group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                    peer TEXT NOT NULL, heads TEXT NOT NULL,
                    PRIMARY KEY(group_id, peer));
                 PRAGMA user_version = 9;
                 COMMIT;",
            )?;
        }
        if v < 10 {
            // where people say they can be paid (see crate::payid): each phone's latest word
            self.conn.execute_batch(
                "BEGIN;
                 CREATE TABLE pay_ids(
                    group_id TEXT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
                    who BLOB NOT NULL, id TEXT NOT NULL, at_ms INTEGER NOT NULL, sig BLOB NOT NULL,
                    PRIMARY KEY(group_id, who));
                 PRAGMA user_version = 10;
                 COMMIT;",
            )?;
        }
        Ok(())
    }

    pub fn keep_key(&self, id: &str, my_name: &str, seed: &[u8], member: bool) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT OR REPLACE INTO kept_keys(group_id, my_name, my_seed, member) VALUES (?1, ?2, ?3, ?4)",
            params![id, my_name, seed, member as i64],
        )?;
        Ok(())
    }

    /// The name and key this phone had in a deleted group, and whether it had been let in.
    pub fn kept_key(&self, id: &str) -> rusqlite::Result<Option<(String, Vec<u8>, bool)>> {
        let mut st = self.conn.prepare("SELECT my_name, my_seed, member FROM kept_keys WHERE group_id = ?1")?;
        let mut rows = st.query_map([id], |r| Ok((r.get(0)?, r.get(1)?, r.get::<_, i64>(2)? != 0)))?;
        rows.next().transpose()
    }

    pub fn groups(&self) -> rusqlite::Result<Vec<GroupRow>> {
        let mut st = self.conn.prepare(
            "SELECT id, name, creator_pk, creator_name, my_name, my_seed, secret, created_ms, archived, currency, pinned_ms, active_ms FROM groups ORDER BY created_ms",
        )?;
        let rows = st.query_map([], |r| {
            let seed: Vec<u8> = r.get(5)?;
            let secret: Vec<u8> = r.get(6)?;
            Ok(GroupRow {
                id: r.get(0)?,
                name: r.get(1)?,
                creator_pk: r.get(2)?,
                creator_name: r.get(3)?,
                my_name: r.get(4)?,
                my_seed: seed.try_into().unwrap_or([0; 32]),
                secret: secret.try_into().unwrap_or([0; 32]),
                created_ms: r.get(7)?,
                archived: r.get::<_, i64>(8)? != 0,
                currency: r.get(9)?,
                pinned_ms: r.get(10)?,
                active_ms: r.get(11)?,
            })
        })?;
        rows.collect()
    }

    pub fn insert_group(&self, g: &GroupRow) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO groups(id, name, creator_pk, creator_name, my_name, my_seed, secret, created_ms, archived, currency, pinned_ms, active_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![g.id, g.name, g.creator_pk, g.creator_name, g.my_name, &g.my_seed[..], &g.secret[..], g.created_ms, g.archived as i64, g.currency, g.pinned_ms, g.active_ms],
        )?;
        Ok(())
    }

    pub fn rename_group(&self, id: &str, name: &str) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE groups SET name = ?2 WHERE id = ?1", params![id, name])?;
        Ok(())
    }

    pub fn set_archived(&self, id: &str, archived: bool) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE groups SET archived = ?2 WHERE id = ?1", params![id, archived as i64])?;
        Ok(())
    }

    pub fn set_pinned(&self, id: &str, pinned_ms: i64) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE groups SET pinned_ms = ?2 WHERE id = ?1", params![id, pinned_ms])?;
        Ok(())
    }

    pub fn set_active(&self, id: &str, active_ms: i64) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE groups SET active_ms = ?2 WHERE id = ?1", params![id, active_ms])?;
        Ok(())
    }

    pub fn set_currency(&self, id: &str, currency: &str) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE groups SET currency = ?2 WHERE id = ?1", params![id, currency])?;
        Ok(())
    }

    /// Bytes this group's history takes on disk (entries only; indexes aside).
    pub fn group_bytes(&self, id: &str) -> rusqlite::Result<i64> {
        // the group row itself (keys, names) plus every stored entry
        self.conn.query_row(
            "SELECT COALESCE((SELECT LENGTH(name) + LENGTH(creator_pk) + LENGTH(creator_name) + LENGTH(my_name)
                                     + LENGTH(my_seed) + LENGTH(secret) FROM groups WHERE id = ?1), 0)
                  + (SELECT COALESCE(SUM(LENGTH(body) + LENGTH(sig)), 0) FROM entries WHERE group_id = ?1)",
            [id],
            |r| r.get(0),
        )
    }

    pub fn delete_group(&self, id: &str) -> rusqlite::Result<()> {
        self.conn.execute("DELETE FROM groups WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn entries(&self, group: &str) -> rusqlite::Result<Vec<(Vec<u8>, Vec<u8>)>> {
        let mut st = self.conn.prepare("SELECT body, sig FROM entries WHERE group_id = ?1 ORDER BY seq")?;
        let rows = st.query_map([group], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect()
    }

    /// Makes every write fail, as a full disk does.
    #[cfg(test)]
    pub fn fail_writes(&self, on: bool) {
        self.conn.pragma_update(None, "query_only", on).unwrap();
    }

    /// Makes [`Self::set_active`] fail and nothing else, as a disk with a few bytes left can.
    #[cfg(test)]
    pub fn fail_active(&self) {
        self.conn.execute_batch("CREATE TEMP TRIGGER no_active BEFORE UPDATE OF active_ms ON main.groups BEGIN SELECT RAISE(FAIL, 'full'); END").unwrap();
    }

    pub fn insert_entries(&mut self, group: &str, envs: &[&Envelope]) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        {
            let mut st = tx.prepare("INSERT OR IGNORE INTO entries(group_id, id, body, sig) VALUES (?1, ?2, ?3, ?4)")?;
            for env in envs {
                let (body, sig) = to_wire(env);
                st.execute(params![group, env.id, body, sig])?;
            }
        }
        tx.commit()
    }

    pub fn upsert_join(&self, group: &str, key: &str, name: &str, at_ms: i64) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO join_requests(group_id, key, name, at_ms) VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(group_id, key) DO UPDATE SET name = excluded.name, at_ms = excluded.at_ms",
            params![group, key, name, at_ms],
        )?;
        Ok(())
    }

    /// The requests still to be answered.
    pub fn joins(&self, group: &str) -> rusqlite::Result<Vec<JoinRow>> {
        let mut st = self.conn.prepare("SELECT key, name, at_ms FROM join_requests WHERE group_id = ?1 AND NOT dismissed ORDER BY at_ms")?;
        let rows = st.query_map([group], |r| Ok(JoinRow { key: r.get(0)?, name: r.get(1)?, at_ms: r.get(2)? }))?;
        rows.collect()
    }

    pub fn dismiss_join(&self, group: &str, key: &str) -> rusqlite::Result<()> {
        self.conn.execute("UPDATE join_requests SET dismissed = 1 WHERE group_id = ?1 AND key = ?2", params![group, key])?;
        Ok(())
    }

    pub fn delete_join(&self, group: &str, key: &str) -> rusqlite::Result<()> {
        self.conn.execute("DELETE FROM join_requests WHERE group_id = ?1 AND key = ?2", params![group, key])?;
        Ok(())
    }

    pub fn record_sync(&self, group: &str, r: &SyncRow) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO sync_log(group_id, peer, name, at_ms, sent, received, via, fp, peer_fp) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(group_id, peer) DO UPDATE SET name = excluded.name, at_ms = excluded.at_ms,
                sent = excluded.sent, received = excluded.received, via = excluded.via,
                fp = excluded.fp, peer_fp = excluded.peer_fp",
            params![group, r.peer, r.name, r.at_ms, r.sent, r.received, r.via, r.fp, r.peer_fp],
        )?;
        Ok(())
    }

    /// Each phone (device key) and the newest entries it's known to hold.
    pub fn peer_heads(&self, group: &str) -> rusqlite::Result<HashMap<String, Vec<String>>> {
        let mut st = self.conn.prepare("SELECT peer, heads FROM peer_heads WHERE group_id = ?1")?;
        let rows = st.query_map([group], |r| {
            let heads: String = r.get(1)?;
            Ok((r.get(0)?, heads.split_whitespace().map(str::to_string).collect()))
        })?;
        rows.collect()
    }

    pub fn set_peer_heads(&self, group: &str, peer: &str, heads: &[String]) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO peer_heads(group_id, peer, heads) VALUES (?1, ?2, ?3)
             ON CONFLICT(group_id, peer) DO UPDATE SET heads = excluded.heads",
            params![group, peer, heads.join(" ")],
        )?;
        Ok(())
    }

    pub fn pay_ids(&self, group: &str) -> rusqlite::Result<Vec<PayId>> {
        let mut st = self.conn.prepare("SELECT who, id, at_ms, sig FROM pay_ids WHERE group_id = ?1 ORDER BY who")?;
        let rows = st.query_map([group], |r| {
            Ok(PayId { who: ByteBuf::from(r.get::<_, Vec<u8>>(0)?), id: r.get(1)?, at: r.get(2)?, sig: ByteBuf::from(r.get::<_, Vec<u8>>(3)?) })
        })?;
        rows.collect()
    }

    pub fn set_pay_id(&self, group: &str, p: &PayId) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT OR REPLACE INTO pay_ids(group_id, who, id, at_ms, sig) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![group, p.who.as_slice(), p.id, p.at, p.sig.as_slice()],
        )?;
        Ok(())
    }

    pub fn syncs(&self, group: &str) -> rusqlite::Result<Vec<SyncRow>> {
        let mut st = self.conn.prepare(
            "SELECT peer, name, at_ms, sent, received, via, fp, peer_fp FROM sync_log WHERE group_id = ?1 ORDER BY at_ms DESC",
        )?;
        let rows = st.query_map([group], |r| {
            Ok(SyncRow {
                peer: r.get(0)?,
                name: r.get(1)?,
                at_ms: r.get(2)?,
                sent: r.get(3)?,
                received: r.get(4)?,
                via: r.get(5)?,
                fp: r.get(6)?,
                peer_fp: r.get(7)?,
            })
        })?;
        rows.collect()
    }

    pub fn has_group(&self, id: &str) -> rusqlite::Result<bool> {
        Ok(self.conn.query_row("SELECT 1 FROM groups WHERE id = ?1", [id], |_| Ok(())).optional()?.is_some())
    }
}

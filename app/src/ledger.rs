//! The app's API over ledger-core: groups and keys, invites/joining, making entries,
//! and the read models the UI shows. Exported to Kotlin through UniFFI; all protocol
//! decisions stay in ledger-core's Replica — this layer only builds entries and asks
//! the replica to accept them.

use crate::codes::{Invite, MemberCard};
use crate::money;
use crate::store::{from_wire, to_wire, GroupRow, Store, SyncRow};
use crate::sync::ENTRY_MAX;
use ed25519_dalek::SigningKey;
use ledger_core::replica::{day_number, Envelope, ReceiveResult, Replica, DATE_FLOOR, DAY_MS, ITEMS_MAX, ITEM_LABEL_MAX, NOTE_MAX};
use ledger_core::h;
use crate::bring;
use serde_bytes::ByteBuf;
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Arc, Mutex, MutexGuard};

pub const NAME_MAX: usize = 40;
/// How many groups can be pinned to the top of the list at once.
pub const PINS_MAX: usize = 3;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum DacError {
    #[error("{msg}")]
    Invalid { msg: String },
    #[error("{msg}")]
    NotAllowed { msg: String },
    #[error("storage: {msg}")]
    Storage { msg: String },
    #[error("sync: {msg}")]
    Sync { msg: String },
}

impl From<rusqlite::Error> for DacError {
    fn from(e: rusqlite::Error) -> Self {
        DacError::Storage { msg: e.to_string() }
    }
}

pub(crate) fn invalid(msg: impl Into<String>) -> DacError {
    DacError::Invalid { msg: msg.into() }
}

type Result<T> = std::result::Result<T, DacError>;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Share {
    pub name: String,
    pub amount: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GroupSummary {
    pub id: String,
    pub name: String,
    pub my_name: String,
    pub is_creator: bool,
    /// False until the creator's ADD_MEMBER for this device has arrived.
    pub is_member: bool,
    pub members: u32,
    pub my_net: i64,
    pub conflicts: u32,
    pub pending_joins: u32,
    /// When this phone last synced this group with anyone (0 = never), and with whom.
    pub last_sync_ms: i64,
    pub last_sync_with: Option<String>,
    pub archived: bool,
    pub currency: String,
    /// The creator removed this phone's person from the group.
    pub removed: bool,
    /// Bytes of history stored for the group on this phone.
    pub bytes: i64,
    /// Everyone in the group now (members still in it, plus ghosts not yet handed over),
    /// creator first, the rest by name: for the overlapping avatars on the group card.
    pub people: Vec<String>,
    /// Pinned to the top of this phone's list. Local only, like `archived`.
    pub pinned: bool,
    /// The group's latest activity as this phone saw it (see `GroupRow::active_ms`).
    pub last_active_ms: i64,
    /// Whoever has the name this phone asked to join under: nobody can let it in as them, so it
    /// has to join again under another. `my_name` then says as much, and is nobody's in the group.
    pub name_taken: Option<String>,
    /// Someone in the group runs a newer version of the app, whose changes this one can't
    /// read: this phone should be updated to keep syncing with them.
    pub needs_update: bool,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum ActivityKind {
    Expense,
    Payment,
    Member,
    /// Someone was removed from the group.
    Removed,
    /// The creator added a ghost (someone without the app).
    Ghost,
    /// A ghost was handed to a real member (paid_by = that member, owed_by = the ghost).
    Assigned,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Activity {
    pub obj: String,
    pub kind: ActivityKind,
    pub note: Option<String>,
    pub total: i64,
    pub paid_by: Vec<Share>,
    pub owed_by: Vec<Share>,
    /// Person who made the latest entry on this object.
    pub author: String,
    pub by_agent: bool,
    pub time_ms: i64,
    pub edited: bool,
    pub voided: bool,
    /// Heads disagree: left out of balances until someone resolves it.
    pub conflicted: bool,
    pub flagged_duplicate: bool,
    /// What this object does to my balance (+ I'm owed more, - I owe more).
    pub my_delta: i64,
    /// Who first added it, and when (the chat view puts my own items on the right).
    pub created_by: String,
    pub created_ms: i64,
    /// People without the app this item named who have since been handed to someone
    /// (their part is shown, and counted, under that person).
    pub handed: Vec<String>,
    /// The expense's sub-items, if it was itemised (empty otherwise).
    pub items: Vec<SubItem>,
    /// The day the spending happened ("YYYY-MM-DD"), when the author set one. A label
    /// only: `created_ms` is still when it was really added, and both should be shown.
    pub date: Option<String>,
    /// Brought over from another app: when that was really done. `created_ms` (and, until it's
    /// edited, `time_ms`) is then the day it happened, so it's listed in its place.
    pub brought_ms: Option<i64>,
    /// The other people in the group whose phones have this item as it is now, and those not
    /// known to have it yet (an edit starts over: they'd have the old version). By name.
    pub has_it: Vec<String>,
    pub not_yet: Vec<String>,
}

/// One line of an itemised expense ("Paneer tikka") and how it's split.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SubItem {
    pub label: String,
    pub owed_by: Vec<Share>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MemberBalance {
    pub name: String,
    pub net: i64,
    pub is_me: bool,
    /// Removed by the creator (their balance stays until settled).
    pub removed: bool,
    /// A ghost: no phone, the creator acts for them until they're assigned to someone.
    pub ghost: bool,
}

/// A ghost, and who it was handed to once assigned.
#[derive(Debug, Clone, uniffi::Record)]
pub struct GhostInfo {
    pub name: String,
    pub assigned_to: Option<String>,
}

/// A post on the group's notes board.
#[derive(Debug, Clone, uniffi::Record)]
pub struct Note {
    pub obj: String,
    pub text: String,
    pub author: String,
    pub time_ms: i64,
    pub mine: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct Settlement {
    pub from: String,
    pub to: String,
    pub amount: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct JoinRequest {
    pub name: String,
    pub key: String,
    pub at_ms: i64,
    /// They chose the name of a person without the app here: approving makes them that person.
    pub is_ghost: bool,
}

/// One item in a person's ledger: their part of it.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LedgerLine {
    pub obj: String,
    pub kind: ActivityKind,
    pub note: Option<String>,
    /// When it was added (an edit doesn't move it).
    pub time_ms: i64,
    /// The day it happened, when that was given; a payment brought over from another app
    /// has one too.
    pub date: Option<String>,
    /// This person's part (what they paid, their share, or the payment amount).
    pub amount: i64,
    /// The item's total.
    pub total: i64,
    /// For payments: the other side.
    pub with_name: Option<String>,
}

/// One item's effect between two people: + means the other person owes this person
/// more because of it, - means this person owes the other more (or paid them back).
#[derive(Debug, Clone, uniffi::Record)]
pub struct PairLine {
    pub obj: String,
    pub kind: ActivityKind,
    pub note: Option<String>,
    pub time_ms: i64,
    pub date: Option<String>,
    pub amount: i64,
}

/// A direct balance with one other person and the items it's made of.
#[derive(Debug, Clone, uniffi::Record)]
pub struct PairBalance {
    pub name: String,
    /// Always > 0; which list it's in says the direction.
    pub amount: i64,
    pub lines: Vec<PairLine>,
}

/// Anyone's ledger: totals with the items behind them, and who they owe / who owes
/// them directly (not simplified). net = paid - share + sent - received
/// = sum(owed_to_me) - sum(i_owe). ("me" = the person this ledger is about.)
#[derive(Debug, Clone, uniffi::Record)]
pub struct PersonLedger {
    pub name: String,
    pub is_me: bool,
    /// Expenses they paid for (their part of paid_by).
    pub paid: i64,
    /// Their share of all expenses (their part of owed_by).
    pub share: i64,
    /// Payments they made / received.
    pub sent: i64,
    pub received: i64,
    pub net: i64,
    pub paid_items: Vec<LedgerLine>,
    pub share_items: Vec<LedgerLine>,
    pub sent_items: Vec<LedgerLine>,
    pub received_items: Vec<LedgerLine>,
    /// People they owe, largest first.
    pub i_owe: Vec<PairBalance>,
    /// People who owe them, largest first.
    pub owed_to_me: Vec<PairBalance>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum SyncStatus {
    /// This phone.
    Me,
    /// Last sync left both phones with identical data, and nothing changed here since.
    InSync,
    /// Synced before, but this phone has changed since (or the phones disagreed).
    Behind,
    Never,
}

/// How each member's phone stands against this one. Members who are InSync also agree
/// with each other (they all match this phone's data).
#[derive(Debug, Clone, uniffi::Record)]
pub struct MemberSync {
    pub name: String,
    pub status: SyncStatus,
    pub last_ms: i64,
    pub via: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncRecord {
    pub name: String,
    pub at_ms: i64,
    pub sent: u32,
    pub received: u32,
    /// "nearby" (Wi-Fi/hotspot session), "file" (an updates file sent over a messenger) or
    /// "cloud" (the group's shared cloud file).
    pub via: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct GroupDetail {
    pub summary: GroupSummary,
    pub creator_name: String,
    pub members: Vec<MemberBalance>,
    pub activity: Vec<Activity>,
    pub duplicates: Vec<Vec<String>>,
    pub suggestions: Vec<Settlement>,
    pub join_requests: Vec<JoinRequest>,
    /// Entries received whose history hasn't arrived yet (resolves on the next sync).
    pub waiting: u32,
    /// People whose phones run a newer version of the app: their changes can't be read here
    /// (and nothing they write after them can apply) until this phone is updated.
    pub newer_version: Vec<String>,
    pub me: PersonLedger,
    /// Latest sync with each phone, newest first.
    pub syncs: Vec<SyncRecord>,
    /// Every member's sync standing against this phone.
    pub peers: Vec<MemberSync>,
    /// The notes board, newest first.
    pub notes: Vec<Note>,
    /// Every ghost ever added, assigned or not.
    pub ghosts: Vec<GhostInfo>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct HistoryItem {
    pub id: String,
    pub kind: String,
    pub author: String,
    pub time_ms: i64,
    pub note: Option<String>,
    pub paid_by: Vec<Share>,
    pub owed_by: Vec<Share>,
    pub is_head: bool,
    /// This version's sub-items, if it was itemised.
    pub items: Vec<SubItem>,
    /// This version's date, if it had one.
    pub date: Option<String>,
}

pub(crate) struct Group {
    pub row: GroupRow,
    pub key: SigningKey,
    pub pk: String,
    pub replica: Replica,
}

pub(crate) struct Inner {
    pub store: Store,
    pub groups: BTreeMap<String, Group>,
    /// Per group, each phone's latest word on what it holds, as passed along in the group's
    /// cloud file (see [crate::bundle::Seen]). Kept in memory: the file itself holds them all.
    pub cloud_seen: HashMap<String, BTreeMap<String, crate::bundle::Seen>>,
}

#[derive(uniffi::Object)]
pub struct Ledger {
    pub(crate) inner: Mutex<Inner>,
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

pub(crate) fn random32() -> [u8; 32] {
    let mut b = [0u8; 32];
    getrandom::fill(&mut b).expect("OS randomness");
    b
}

pub(crate) fn random_obj(prefix: &str) -> String {
    format!("{prefix}-{}", hex::encode(&random32()[..8]))
}

/// The simulator's gid(): one group per creator key, which is why every group gets a fresh key.
pub fn group_id(creator_pk: &str) -> String {
    h(&vec!["group".to_string(), creator_pk.to_string(), "nonce-1".to_string()]).expect("hash")
}

pub(crate) fn pk_of(key: &SigningKey) -> String {
    hex::encode(key.verifying_key().to_bytes())
}

/// Whether `key` could be a device key: 64 lowercase hex digits. Keys also come from outside
/// (a scanned card, a peer's request), so they're checked before anything is made of them.
pub(crate) fn is_key(key: &str) -> bool {
    key.len() == 64 && key.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

pub(crate) fn clean_name(name: &str) -> Result<String> {
    let n = name.trim().to_string();
    if n.is_empty() || n.chars().count() > NAME_MAX {
        return Err(invalid(format!("Name must be 1-{NAME_MAX} characters")));
    }
    Ok(n)
}

pub(crate) fn clean_note(note: Option<String>) -> Result<Option<String>> {
    let Some(n) = note.map(|n| n.trim().to_string()).filter(|n| !n.is_empty()) else { return Ok(None) };
    if n.chars().count() > NOTE_MAX {
        return Err(invalid(format!("Description can be at most {NOTE_MAX} characters")));
    }
    Ok(Some(n))
}

/// Merge repeated names, drop nothing silently, sort by name (the protocol's encoding).
pub(crate) fn side(shares: &[Share]) -> Result<Vec<Share>> {
    let mut m: BTreeMap<String, i64> = BTreeMap::new();
    for s in shares {
        if s.amount <= 0 {
            return Err(invalid("Every amount must be more than zero"));
        }
        let e = m.entry(s.name.clone()).or_insert(0);
        *e = e.checked_add(s.amount).ok_or_else(|| invalid("Amount too large"))?;
    }
    if m.is_empty() {
        return Err(invalid("Pick at least one person"));
    }
    Ok(m.into_iter().map(|(name, amount)| Share { name, amount }).collect())
}

/// Trims labels, checks them, and merges each item's split like a side.
fn clean_items(items: Vec<SubItem>) -> Result<Vec<SubItem>> {
    if items.len() > ITEMS_MAX {
        return Err(invalid(format!("An expense can have at most {ITEMS_MAX} subitems")));
    }
    items
        .into_iter()
        .map(|it| {
            let label = it.label.trim().to_string();
            if label.is_empty() {
                return Err(invalid("Give every subitem a name"));
            }
            if label.chars().count() > ITEM_LABEL_MAX {
                return Err(invalid(format!("Item names can be at most {ITEM_LABEL_MAX} characters")));
            }
            let owed_by = side(&it.owed_by).map_err(|e| match e {
                DacError::Invalid { msg } => invalid(format!("{label}: {msg}")),
                other => other,
            })?;
            Ok(SubItem { label, owed_by })
        })
        .collect()
}

fn items_json(items: &[SubItem]) -> Value {
    Value::Array(items.iter().map(|it| json!([it.label, side_json(&it.owed_by)])).collect())
}

/// An entry's sub-items (empty if it has none), each split folded like its sides.
fn items_of(d: &BTreeMap<String, Value>, gh: &BTreeMap<String, Option<String>>) -> Vec<SubItem> {
    d.get("items")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(|it| {
            Some(SubItem { label: it.get(0)?.as_str()?.to_string(), owed_by: fold_shares(shares_of(it.get(1)), gh) })
        })
        .collect()
}

pub(crate) fn side_json(s: &[Share]) -> Value {
    Value::Array(s.iter().map(|x| json!([x.name, x.amount])).collect())
}

fn shares_of(v: Option<&Value>) -> Vec<Share> {
    v.and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(|p| Some(Share { name: p.get(0)?.as_str()?.to_string(), amount: p.get(1)?.as_i64()? }))
        .collect()
}

/// The name money is counted under: an assigned ghost's is its member's. Shares that
/// end up under one name are merged, so a side never lists a person twice.
fn fold_shares(shares: Vec<Share>, gh: &BTreeMap<String, Option<String>>) -> Vec<Share> {
    let mut out: Vec<Share> = Vec::new();
    for s in shares {
        let name = gh.get(&s.name).cloned().flatten().unwrap_or(s.name);
        match out.iter_mut().find(|x| x.name == name) {
            Some(x) => x.amount += s.amount,
            None => out.push(Share { name, amount: s.amount }),
        }
    }
    out
}

fn date_of(d: &BTreeMap<String, Value>) -> Option<String> {
    d.get("date").and_then(Value::as_str).map(str::to_string)
}

/// An expense's date as the protocol takes it: blank = none; else a real "YYYY-MM-DD"
/// from DATE_FLOOR to tomorrow (UTC, so a phone ahead of UTC can still pick its own today).
pub(crate) fn clean_date(date: Option<String>) -> Result<Option<String>> {
    let Some(t) = date.map(|t| t.trim().to_string()).filter(|t| !t.is_empty()) else { return Ok(None) };
    let n = day_number(&t).ok_or_else(|| invalid("That isn't a date"))?;
    if day_number(DATE_FLOOR).is_some_and(|floor| n < floor) {
        return Err(invalid("Pick a date from 2000 on"));
    }
    if n > now_ms().div_euclid(DAY_MS) + 1 {
        return Err(invalid("An expense can't be dated in the future"));
    }
    Ok(Some(t))
}

fn note_of(d: &BTreeMap<String, Value>) -> Option<String> {
    d.get("note").and_then(Value::as_str).map(str::to_string)
}

/// A peer's current name in the group if its key is a member by now, else what we knew then.
fn peer_name(mem: &std::collections::HashMap<String, String>, r: &SyncRow) -> String {
    mem.get(&r.peer).cloned().unwrap_or_else(|| r.name.clone())
}

/// Three uppercase letters (ISO 4217 shape); the app maps codes to symbols.
pub(crate) fn clean_currency(c: &str) -> Result<String> {
    let c = c.trim().to_uppercase();
    if c.len() == 3 && c.bytes().all(|b| b.is_ascii_uppercase()) {
        Ok(c)
    } else {
        Err(invalid("Pick a currency"))
    }
}

pub(crate) fn not_allowed(what: &str) -> DacError {
    DacError::NotAllowed { msg: format!("{what} was refused by the ledger rules") }
}

/// The group's history as stored, rebuilt entry by entry.
fn replay(store: &Store, row: &GroupRow) -> Result<Replica> {
    let mut replica = Replica::new(row.creator_pk.clone(), row.creator_name.clone(), row.id.clone());
    for (body, sig) in store.entries(&row.id)? {
        if let Some(env) = from_wire(&body, &sig) {
            replica.receive(env);
        }
    }
    replica.take_fresh();
    Ok(replica)
}

impl Group {
    fn is_creator(&self) -> bool {
        self.row.creator_pk == self.pk
    }

    /// Whoever here goes by `name` already, so that nobody new can. (Capitals aside: "raj" beside
    /// "Raj" reads as one person.) Someone without the app makes way for whoever joins with
    /// exactly their name, and becomes them.
    fn holder(&self, name: &str) -> Option<String> {
        let same = |n: &String| n.to_lowercase() == name.to_lowercase();
        let ghosts = self.replica.ghost_members();
        let member = self.replica.member_keys().into_values().find(same);
        member.or_else(|| if matches!(ghosts.get(name), Some(None)) { None } else { ghosts.into_keys().find(same) })
    }

    /// Who has the name this phone is waiting to be let in under (see `GroupSummary::name_taken`).
    fn name_taken(&self) -> Option<String> {
        if self.replica.member_keys().contains_key(&self.pk) { None } else { self.holder(&self.row.my_name) }
    }

    /// This phone's person, by their name in the group.
    fn me(&self) -> String {
        match self.name_taken() {
            Some(_) => format!("another {}", self.row.my_name),
            None => self.row.my_name.clone(),
        }
    }
}

impl Inner {
    pub(crate) fn group(&self, gid: &str) -> Result<&Group> {
        self.groups.get(gid).ok_or_else(|| invalid("Unknown group"))
    }

    fn group_mut(&mut self, gid: &str) -> Result<&mut Group> {
        self.groups.get_mut(gid).ok_or_else(|| invalid("Unknown group"))
    }

    fn load_group(&self, row: GroupRow) -> Result<Group> {
        let key = SigningKey::from_bytes(&row.my_seed);
        let replica = replay(&self.store, &row)?;
        Ok(Group { pk: pk_of(&key), key, row, replica })
    }

    fn add_group(&mut self, row: GroupRow) -> Result<String> {
        if self.store.has_group(&row.id)? {
            return Err(invalid("You are already in this group"));
        }
        self.store.insert_group(&row)?;
        let id = row.id.clone();
        let g = self.load_group(row)?;
        self.groups.insert(id.clone(), g);
        Ok(id)
    }

    /// Persist everything the replica stored since last time; returns how many.
    pub(crate) fn persist(&mut self, gid: &str) -> Result<u32> {
        let g = self.groups.get_mut(gid).ok_or_else(|| invalid("Unknown group"))?;
        let fresh = g.replica.take_fresh();
        let envs: Vec<&Envelope> = fresh.iter().filter_map(|i| g.replica.get(i)).collect();
        if let Err(e) = self.store.insert_entries(gid, &envs) {
            // not on disk (it's full, say): take it out of memory too. Kept there, it would
            // look saved, and whatever came next would build on an entry that a restart loses.
            g.replica = replay(&self.store, &g.row)?;
            return Err(e.into());
        }
        // Activity for the group list: each entry at its own time, but no later than now, the
        // moment it reached this phone. Fixed once stored, so a future-dated entry can't keep
        // the group pinned to the top; an old entry synced late doesn't jump it up either.
        let now = now_ms();
        let newest = envs.iter().map(|e| e.entry.time.min(now)).max();
        let n = envs.len() as u32;
        if let Some(t) = newest.filter(|t| *t > g.row.active_ms) {
            g.row.active_ms = t;
            // (the entries are stored by now, and this is only the group's place in the list:
            // calling it a failed save would have someone put the same expense in twice)
            let _ = self.store.set_active(gid, t);
        }
        Ok(n)
    }

    /// Sign an entry with this device's key for the group and submit it like any other.
    fn submit(&mut self, gid: &str, kind: &str, obj: &str, data: BTreeMap<String, Value>, what: &str) -> Result<()> {
        let g = self.group_mut(gid)?;
        let env = g.replica.make(&g.key, &g.pk, kind, obj, data, now_ms());
        // (a hundred subitems among forty people: once stored it would stop the group syncing
        // nearby for good, as nothing written after it can arrive without it)
        if to_wire(&env).0.len() > ENTRY_MAX {
            return Err(invalid("That's too much for one expense. Make it two, or put some subitems together"));
        }
        match g.replica.receive(env) {
            ReceiveResult::Stored => {
                self.persist(gid)?;
                Ok(())
            }
            _ => Err(not_allowed(what)),
        }
    }

    pub(crate) fn receive_wire(&mut self, gid: &str, items: &[(Vec<u8>, Vec<u8>)]) -> Result<u32> {
        self.receive(gid, items.iter().filter_map(|(body, sig)| from_wire(body, sig)).collect())
    }

    pub(crate) fn receive(&mut self, gid: &str, entries: Vec<Envelope>) -> Result<u32> {
        let g = self.group_mut(gid)?;
        for env in entries {
            g.replica.receive(env);
        }
        self.persist(gid)
    }

    pub(crate) fn record_join(&mut self, gid: &str, name: &str, key: &str) -> Result<()> {
        let g = self.group(gid)?;
        if !g.is_creator() || g.replica.member_keys().contains_key(key) || !is_key(key) {
            return Ok(());
        }
        let name = clean_name(name)?;
        self.store.upsert_join(gid, key, &name, now_ms())?;
        Ok(())
    }

    /// Remember the latest sync with `peer` (a device key, if the peer said who it is).
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn record_sync(&mut self, gid: &str, peer: Option<&str>, fallback: &str, sent: u32, received: u32, via: &str, fp: &str, peer_fp: &str) -> Result<()> {
        let row = SyncRow {
            peer: peer.unwrap_or(fallback).to_string(),
            name: fallback.to_string(),
            at_ms: now_ms(),
            sent: sent as i64,
            received: received as i64,
            via: via.to_string(),
            fp: fp.to_string(),
            peer_fp: peer_fp.to_string(),
        };
        self.store.record_sync(gid, &row)?;
        Ok(())
    }

    /// A short hash of this phone's history for the group (its heads determine all of it).
    pub(crate) fn fingerprint(&self, gid: &str) -> Result<String> {
        let heads = self.group(gid)?.replica.heads_all();
        Ok(h(&heads).map_err(|e| invalid(e.to_string()))?[..16].to_string())
    }

    fn summary(&self, g: &Group) -> Result<GroupSummary> {
        let st = g.replica.state();
        let mem = g.replica.member_keys();
        let gone = g.replica.removed_members();
        let mut people: HashSet<&String> = mem.values().filter(|n| !gone.contains(*n)).collect();
        let gh = g.replica.ghost_members();
        people.extend(gh.iter().filter(|(_, to)| to.is_none()).map(|(n, _)| n));
        let syncs = self.store.syncs(&g.row.id)?;
        let last = syncs.first();
        let me = g.me();
        let removed = gone.contains(&me);
        Ok(GroupSummary {
            id: g.row.id.clone(),
            name: g.row.name.clone(),
            is_creator: g.is_creator(),
            is_member: mem.contains_key(&g.pk) && !removed,
            members: people.len() as u32,
            my_net: st.net.get(&me).copied().unwrap_or(0),
            my_name: me,
            name_taken: g.name_taken(),
            conflicts: st.conflicts.len() as u32,
            pending_joins: if g.is_creator() { self.store.joins(&g.row.id)?.len() as u32 } else { 0 },
            last_sync_ms: last.map(|r| r.at_ms).unwrap_or(0),
            last_sync_with: last.map(|r| peer_name(&mem, r)),
            archived: g.row.archived,
            pinned: g.row.pinned_ms > 0 && !g.row.archived,
            last_active_ms: g.row.active_ms,
            needs_update: !g.replica.newer_authors().is_empty(),
            currency: g.row.currency.clone(),
            removed,
            bytes: self.store.group_bytes(&g.row.id)?,
            people: {
                let creator = &g.row.creator_name;
                let mut v: Vec<String> = people.iter().map(|n| (*n).clone()).collect();
                v.sort_by(|a, b| (a != creator).cmp(&(b != creator)).then(a.cmp(b)));
                v
            },
        })
    }

    fn add_member(&mut self, gid: &str, name: &str, key: &str) -> Result<()> {
        let name = clean_name(name)?;
        let g = self.group(gid)?;
        if !g.is_creator() {
            return Err(DacError::NotAllowed { msg: format!("Only {} (who created the group) can add people", g.row.creator_name) });
        }
        let mem = g.replica.member_keys();
        if mem.contains_key(key) {
            self.store.delete_join(gid, key)?;
            return Ok(());
        }
        if let Some(n) = g.holder(&name) {
            let again = "Ask them to delete the group on their phone and join again";
            return Err(invalid(match g.replica.ghost_members().get(&n) {
                Some(None) => format!("{n} is already here without the app. {again} as \"{n}\" to take that over, or with another name"),
                Some(Some(to)) if *to != n => format!("{n} was handed to {to} already. {again} with another name"),
                _ => format!("Someone called {n} is already in the group. {again} with another name"),
            }));
        }
        let data = BTreeMap::from([("member".to_string(), json!(name)), ("key".to_string(), json!(key))]);
        self.submit(gid, "ADD_MEMBER", &format!("m-{}", &key[..16]), data, "Adding this person")?;
        self.store.delete_join(gid, key)?;
        Ok(())
    }
}

#[uniffi::export]
impl Ledger {
    /// Open (or create) the database at `path` and rebuild every group's replica from it.
    #[uniffi::constructor]
    pub fn open(path: String) -> Result<Arc<Self>> {
        let store = Store::open(&path)?;
        let mut inner = Inner { store, groups: BTreeMap::new(), cloud_seen: HashMap::new() };
        for row in inner.store.groups()? {
            let id = row.id.clone();
            let mut g = inner.load_group(row)?;
            if g.row.active_ms == 0 {
                // a group from before v6: work it out once from what's stored, as above
                let now = now_ms();
                let t = g.replica.envelopes().iter().map(|e| e.entry.time.min(now)).max().unwrap_or(0).max(g.row.created_ms.min(now));
                g.row.active_ms = t;
                inner.store.set_active(&id, t)?;
            }
            inner.groups.insert(id, g);
        }
        Ok(Arc::new(Ledger { inner: Mutex::new(inner) }))
    }

    pub fn groups(&self) -> Result<Vec<GroupSummary>> {
        let inner = self.lock();
        let mut out = inner.groups.values().map(|g| inner.summary(g)).collect::<Result<Vec<_>>>()?;
        // Pinned first, then the most recently active, like a chat list. Name breaks ties so
        // the order is stable.
        out.sort_by(|a, b| b.pinned.cmp(&a.pinned).then(b.last_active_ms.cmp(&a.last_active_ms)).then(a.name.cmp(&b.name)).then(a.id.cmp(&b.id)));
        Ok(out)
    }

    /// New group with this device as creator. Returns the group id.
    pub fn create_group(&self, name: String, my_name: String, currency: String) -> Result<String> {
        let (name, my_name) = (clean_name(&name)?, clean_name(&my_name)?);
        let seed = random32();
        let pk = pk_of(&SigningKey::from_bytes(&seed));
        let row = GroupRow {
            id: group_id(&pk),
            name,
            creator_pk: pk,
            creator_name: my_name.clone(),
            my_name,
            my_seed: seed,
            secret: random32(),
            created_ms: now_ms(),
            archived: false,
            currency: clean_currency(&currency)?,
            pinned_ms: 0,
            active_ms: now_ms(),
        };
        self.lock().add_group(row)
    }

    /// QR text that lets someone join. Any member can show it; the creator approves.
    pub fn invite_code(&self, gid: String) -> Result<String> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        Ok(Invite {
            name: g.row.name.clone(),
            creator: g.row.creator_pk.clone(),
            creator_name: g.row.creator_name.clone(),
            secret: ByteBuf::from(g.row.secret.to_vec()),
            currency: Some(g.row.currency.clone()),
        }
        .encode())
    }

    /// Join from a scanned invite: makes a fresh key for this group. Until the creator adds
    /// it (by scanning our member card, or approving our request during a sync) we can
    /// sync and read the group but not add anything.
    pub fn join_group(&self, invite: String, my_name: String) -> Result<String> {
        let inv = Invite::decode(&invite).ok_or_else(|| invalid("That isn't a whole group invite"))?;
        let gid = group_id(&inv.creator);
        // Rejoining a group this phone deleted: come back as yourself, with your old key and
        // name, so the group recognises you and your history syncs straight back.
        // Someone never let in has no history to come back to, so they may pick another name
        // (theirs may be taken, which is why they weren't); under the same one they keep their
        // key, in case the creator did add them and this phone hadn't heard yet.
        let kept = self.lock().store.kept_key(&gid)?;
        let (my_name, my_seed, known) = match kept {
            Some((name, seed, member)) if seed.len() == 32 && (member || name == my_name.trim()) => {
                (name, seed.try_into().map_err(|_| invalid("Bad key"))?, member)
            }
            _ => (clean_name(&my_name)?, random32(), false),
        };
        // (the creator themself, back after deleting the group, does have the creator's name)
        if !known && my_name.to_lowercase() == inv.creator_name.to_lowercase() {
            return Err(invalid(format!("{my_name} is taken by the group's creator; pick another name")));
        }
        let row = GroupRow {
            id: group_id(&inv.creator),
            name: clean_name(&inv.name).unwrap_or_else(|_| "Group".into()),
            creator_pk: inv.creator,
            creator_name: inv.creator_name,
            my_name,
            my_seed,
            secret: inv.secret.to_vec().try_into().map_err(|_| invalid("Bad invite"))?,
            created_ms: now_ms(),
            archived: false,
            currency: inv.currency.as_deref().and_then(|c| clean_currency(c).ok()).unwrap_or_else(|| "INR".into()),
            pinned_ms: 0,
            active_ms: now_ms(),
        };
        self.lock().add_group(row)
    }

    /// QR text the joiner shows the creator, who scans it with `accept_member_card`.
    pub fn member_card(&self, gid: String) -> Result<String> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        Ok(MemberCard { group: gid.clone(), name: g.row.my_name.clone(), key: g.pk.clone() }.encode())
    }

    /// Creator scans a joiner's card: adds them (ADD_MEMBER). Returns their name.
    pub fn accept_member_card(&self, card: String) -> Result<String> {
        let c = MemberCard::decode(&card).ok_or_else(|| invalid("That QR code isn't a member card"))?;
        if !is_key(&c.key) {
            return Err(invalid("Bad member card"));
        }
        self.lock().add_member(&c.group, &c.name, &c.key)?;
        Ok(c.name)
    }

    pub fn approve_join(&self, gid: String, key: String) -> Result<()> {
        let mut inner = self.lock();
        let req = inner.store.joins(&gid)?.into_iter().find(|j| j.key == key).ok_or_else(|| invalid("No such request"))?;
        inner.add_member(&gid, &req.name, &key)
    }

    /// Turns a request down for good: the phone that sent it goes on asking at every sync. Whoever
    /// it was can still be added from their member card.
    pub fn dismiss_join(&self, gid: String, key: String) -> Result<()> {
        Ok(self.lock().store.dismiss_join(&gid, &key)?)
    }

    pub fn rename_group(&self, gid: String, name: String) -> Result<()> {
        let name = clean_name(&name)?;
        let mut inner = self.lock();
        inner.store.rename_group(&gid, &name)?;
        inner.group_mut(&gid)?.row.name = name;
        Ok(())
    }

    /// Archive (hide from the main list) or restore. Local to this phone; still syncs.
    pub fn set_archived(&self, gid: String, archived: bool) -> Result<()> {
        let mut inner = self.lock();
        inner.group(&gid)?;
        inner.store.set_archived(&gid, archived)?;
        let g = inner.group_mut(&gid)?;
        g.row.archived = archived;
        // archiving unpins: a hidden group can't hold one of the few pinned places
        if archived && g.row.pinned_ms > 0 {
            g.row.pinned_ms = 0;
            inner.store.set_pinned(&gid, 0)?;
        }
        Ok(())
    }

    /// Pin a group to the top of this phone's list, or unpin it. Local to this phone.
    pub fn set_pinned(&self, gid: String, pinned: bool) -> Result<()> {
        let mut inner = self.lock();
        let g = inner.group(&gid)?;
        if pinned && g.row.archived {
            return Err(invalid("Restore the group before pinning it"));
        }
        if pinned && g.row.pinned_ms > 0 {
            return Ok(());
        }
        if pinned {
            let count = inner.groups.values().filter(|o| o.row.pinned_ms > 0 && !o.row.archived).count();
            if count >= PINS_MAX {
                return Err(invalid(format!("You can pin up to {PINS_MAX} groups. Unpin one first")));
            }
        }
        let ms = if pinned { now_ms().max(1) } else { 0 };
        inner.store.set_pinned(&gid, ms)?;
        inner.group_mut(&gid)?.row.pinned_ms = ms;
        Ok(())
    }

    /// The group's display currency on this phone (ISO 4217, e.g. "INR", "EUR").
    pub fn set_currency(&self, gid: String, currency: String) -> Result<()> {
        let c = clean_currency(&currency)?;
        let mut inner = self.lock();
        inner.store.set_currency(&gid, &c)?;
        inner.group_mut(&gid)?.row.currency = c;
        Ok(())
    }

    /// The creator removes someone. Their past debts stay and can be settled.
    pub fn remove_member(&self, gid: String, name: String) -> Result<()> {
        let mut inner = self.lock();
        let g = inner.group(&gid)?;
        if !g.is_creator() {
            return Err(DacError::NotAllowed { msg: format!("Only {} (who created the group) can remove people", g.row.creator_name) });
        }
        let data = BTreeMap::from([("member".to_string(), json!(name))]);
        inner.submit(&gid, "REMOVE_MEMBER", &random_obj("r"), data, "Removing this person")
    }

    /// The creator adds a ghost: someone without the app (or everyone, in a solo group).
    pub fn add_ghost(&self, gid: String, name: String) -> Result<()> {
        let name = clean_name(&name)?;
        let mut inner = self.lock();
        let g = inner.group(&gid)?;
        if !g.is_creator() {
            return Err(DacError::NotAllowed { msg: format!("Only {} (who created the group) can add people without the app", g.row.creator_name) });
        }
        // "raj" beside "Raj" would be two people to the ledger and one to everybody reading it
        let taken = g.replica.member_keys().into_values().chain(g.replica.ghost_members().into_keys()).find(|n| n.to_lowercase() == name.to_lowercase());
        if let Some(n) = taken {
            return Err(invalid(format!("{n} is already in this group")));
        }
        let data = BTreeMap::from([("member".to_string(), json!(name))]);
        inner.submit(&gid, "ADD_GHOST", &random_obj("g"), data, "Adding this person")
    }

    /// The creator hands a ghost to a real member: the ghost's history becomes theirs.
    pub fn assign_ghost(&self, gid: String, ghost: String, to: String) -> Result<()> {
        let mut inner = self.lock();
        let g = inner.group(&gid)?;
        if !g.is_creator() {
            return Err(DacError::NotAllowed { msg: format!("Only {} (who created the group) can do that", g.row.creator_name) });
        }
        let data = BTreeMap::from([("member".to_string(), json!(ghost)), ("to".to_string(), json!(to))]);
        inner.submit(&gid, "ASSIGN_GHOST", &random_obj("a"), data, "Assigning")
    }

    /// Post on the notes board.
    pub fn add_note(&self, gid: String, text: String) -> Result<String> {
        let t = text.trim().to_string();
        if t.is_empty() || t.chars().count() > ledger_core::replica::NOTE_TEXT_MAX {
            return Err(invalid(format!("A note is 1-{} characters", ledger_core::replica::NOTE_TEXT_MAX)));
        }
        let obj = random_obj("n");
        self.lock().submit(&gid, "NOTE", &obj, BTreeMap::from([("text".to_string(), json!(t))]), "This note")?;
        Ok(obj)
    }

    /// Take your own note down.
    pub fn delete_note(&self, gid: String, obj: String) -> Result<()> {
        self.lock().submit(&gid, "VOID_NOTE", &obj, BTreeMap::new(), "Removing this note")
    }

    /// Removes the group from this phone only. Its key (32 bytes) and your name are kept,
    /// so rejoining with any invite makes you yourself again rather than a new member.
    pub fn leave_group(&self, gid: String) -> Result<()> {
        let mut inner = self.lock();
        let (name, seed, member) = {
            let g = inner.group(&gid)?;
            // (removed counts as not let in: that key can't be again, so they come back as someone new)
            let member = g.replica.member_keys().contains_key(&g.pk) && !g.replica.removed_members().contains(&g.row.my_name);
            (g.row.my_name.clone(), g.row.my_seed.to_vec(), member)
        };
        inner.store.keep_key(&gid, &name, &seed, member)?;
        inner.store.delete_group(&gid)?;
        inner.groups.remove(&gid);
        Ok(())
    }

    pub fn add_expense(&self, gid: String, note: Option<String>, paid_by: Vec<Share>, owed_by: Vec<Share>) -> Result<String> {
        let obj = random_obj("e");
        self.write_expense(&gid, "EXPENSE", &obj, note, paid_by, owed_by, None)?;
        Ok(obj)
    }

    /// CORRECT: replaces the expense; also how a conflict is resolved (it supersedes every head).
    pub fn edit_expense(&self, gid: String, obj: String, note: Option<String>, paid_by: Vec<Share>, owed_by: Vec<Share>) -> Result<()> {
        self.write_expense(&gid, "CORRECT", &obj, note, paid_by, owed_by, None)
    }

    /// An expense made of sub-items, each split its own way. The expense's split is
    /// what the items add up to, person by person, so the two can never disagree.
    pub fn add_itemised_expense(&self, gid: String, note: Option<String>, paid_by: Vec<Share>, items: Vec<SubItem>) -> Result<String> {
        let obj = random_obj("e");
        self.write_itemised(&gid, "EXPENSE", &obj, note, paid_by, items, None)?;
        Ok(obj)
    }

    /// Replaces an expense with an itemised one (or re-itemises it).
    pub fn edit_itemised_expense(&self, gid: String, obj: String, note: Option<String>, paid_by: Vec<Share>, items: Vec<SubItem>) -> Result<()> {
        self.write_itemised(&gid, "CORRECT", &obj, note, paid_by, items, None)
    }

    /// Add (obj = None) or replace (CORRECT) an expense, with everything it can carry: a
    /// note, sub-items (when non-empty they define the split and `owed_by` is ignored), and
    /// an optional date. Returns the expense's id. Replacing writes the whole expense,
    /// so pass the date it already has to keep it.
    #[allow(clippy::too_many_arguments)]
    pub fn save_expense(
        &self,
        gid: String,
        obj: Option<String>,
        note: Option<String>,
        paid_by: Vec<Share>,
        owed_by: Vec<Share>,
        items: Vec<SubItem>,
        date: Option<String>,
    ) -> Result<String> {
        let (kind, obj) = match obj {
            Some(o) => ("CORRECT", o),
            None => ("EXPENSE", random_obj("e")),
        };
        if items.is_empty() {
            self.write_expense(&gid, kind, &obj, note, paid_by, owed_by, date)?;
        } else {
            self.write_itemised(&gid, kind, &obj, note, paid_by, items, date)?;
        }
        Ok(obj)
    }

    pub fn add_payment(&self, gid: String, from: String, to: String, amount: i64, note: Option<String>) -> Result<String> {
        let obj = random_obj("p");
        self.write_payment(&gid, "PAY", &obj, from, to, amount, note)?;
        Ok(obj)
    }

    /// CORRECT_PAY: same pair as the original payment, new amount/note.
    pub fn edit_payment(&self, gid: String, obj: String, amount: i64, note: Option<String>) -> Result<()> {
        let (from, to) = {
            let inner = self.lock();
            let g = inner.group(&gid)?;
            let orig = g.replica.object_history(&obj).into_iter().find(|e| e.entry.kind == "PAY").ok_or_else(|| invalid("No such payment"))?;
            let d = &orig.entry.data;
            (d["from"].as_str().unwrap_or("").to_string(), d["to"].as_str().unwrap_or("").to_string())
        };
        self.write_payment(&gid, "CORRECT_PAY", &obj, from, to, amount, note)
    }

    /// VOID / VOID_PAY: takes the object out of balances (and objects to it, see the lock).
    pub fn delete_item(&self, gid: String, obj: String) -> Result<()> {
        let mut inner = self.lock();
        let g = inner.group(&gid)?;
        let hist = g.replica.object_history(&obj);
        let kind = if hist.iter().any(|e| e.entry.kind == "PAY") {
            "VOID_PAY"
        } else if hist.iter().any(|e| e.entry.kind == "EXPENSE") {
            "VOID"
        } else {
            return Err(invalid("Nothing to delete"));
        };
        inner.submit(&gid, kind, &obj, BTreeMap::new(), "Deleting this")
    }

    /// Whether this phone may edit or delete the expense or payment `obj`: the ledger takes
    /// changes only from someone it names, or who acts for someone it names. Asked before
    /// offering Edit and Delete, by trying a delete against the rules without storing it.
    pub fn can_change(&self, gid: String, obj: String) -> Result<bool> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let hist = g.replica.object_history(&obj);
        let kind = if hist.iter().any(|e| e.entry.kind == "PAY") {
            "VOID_PAY"
        } else if hist.iter().any(|e| e.entry.kind == "EXPENSE") {
            "VOID"
        } else {
            return Ok(false);
        };
        let env = g.replica.make(&g.key, &g.pk, kind, &obj, BTreeMap::new(), now_ms());
        Ok(g.replica.would_accept(&env))
    }

    /// Whether this phone may record a payment from `from` to `to`: the ledger takes one only
    /// from either of them, or from whoever acts for them. Tried against the rules, not stored.
    pub fn can_pay(&self, gid: String, from: String, to: String) -> Result<bool> {
        if from == to {
            return Ok(false);
        }
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let data = BTreeMap::from([("from".to_string(), json!(from)), ("to".to_string(), json!(to)), ("amount".to_string(), json!(1))]);
        let env = g.replica.make(&g.key, &g.pk, "PAY", &random_obj("p"), data, now_ms());
        Ok(g.replica.would_accept(&env))
    }

    pub fn detail(&self, gid: String) -> Result<GroupDetail> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let st = g.replica.state();
        let mem = g.replica.member_keys();
        let agents = g.replica.agent_keys();
        let me = g.me();
        let dup_objs: HashSet<&String> = st.duplicates.iter().flatten().collect();
        let conflicted: HashSet<&String> = st.conflicts.iter().collect();
        let gh = g.replica.ghost_members();

        // what each other person's phone (any of theirs) is known to hold
        let gone = g.replica.removed_members();
        let known = inner.store.peer_heads(&gid)?;
        let mut held = BTreeMap::new();
        for name in mem.values().filter(|n| **n != me && !gone.contains(*n)) {
            let keys: HashSet<&str> = mem.iter().filter(|(_, n)| *n == name).map(|(k, _)| k.as_str()).collect();
            let ids = keys.iter().filter_map(|k| known.get(*k)).flatten().map(String::as_str);
            held.insert(name.clone(), g.replica.held(&keys, ids));
        }
        let mut activity = Vec::new();
        let mut notes = Vec::new();
        for (obj, heads) in g.replica.object_heads() {
            let head = heads[0];
            let hist = g.replica.object_history(&obj);
            let first = hist[0];
            let kind = match first.entry.kind.as_str() {
                "EXPENSE" => ActivityKind::Expense,
                "PAY" => ActivityKind::Payment,
                "ADD_MEMBER" => ActivityKind::Member,
                "REMOVE_MEMBER" => ActivityKind::Removed,
                "ADD_GHOST" => ActivityKind::Ghost,
                "ASSIGN_GHOST" => ActivityKind::Assigned,
                "NOTE" => {
                    if heads.iter().all(|h| h.entry.kind == "NOTE") {
                        let author = mem.get(&first.entry.author).cloned().unwrap_or_default();
                        notes.push(Note {
                            text: first.entry.data.get("text").and_then(Value::as_str).unwrap_or("").to_string(),
                            mine: author == me,
                            author,
                            time_ms: first.entry.time,
                            obj,
                        });
                    }
                    continue;
                }
                _ => continue, // devices and agent keys aren't shown as activity
            };
            // A voided object shows what it was before the VOID.
            let shown = hist.iter().rev().find(|e| !e.entry.kind.starts_with("VOID")).copied().unwrap_or(first);
            let d = &shown.entry.data;
            let handed: Vec<String> = {
                let raw: Vec<Share> = match kind {
                    ActivityKind::Expense => [shares_of(d.get("paid_by")), shares_of(d.get("owed_by"))].concat(),
                    ActivityKind::Payment => ["from", "to"]
                        .iter()
                        .filter_map(|k| d.get(*k).and_then(Value::as_str))
                        .map(|n| Share { name: n.to_string(), amount: 0 })
                        .collect(),
                    _ => vec![],
                };
                let mut v: Vec<String> = raw
                    .into_iter()
                    .map(|x| x.name)
                    .filter(|n| matches!(gh.get(n), Some(Some(to)) if to != n))
                    .collect();
                v.sort();
                v.dedup();
                v
            };
            let (paid_by, owed_by) = match kind {
                ActivityKind::Expense => (fold_shares(shares_of(d.get("paid_by")), &gh), fold_shares(shares_of(d.get("owed_by")), &gh)),
                ActivityKind::Payment => {
                    let amount = d.get("amount").and_then(Value::as_i64).unwrap_or(0);
                    let f = d.get("from").and_then(Value::as_str).unwrap_or("").to_string();
                    let t = d.get("to").and_then(Value::as_str).unwrap_or("").to_string();
                    (fold_shares(vec![Share { name: f, amount }], &gh), fold_shares(vec![Share { name: t, amount }], &gh))
                }
                ActivityKind::Member | ActivityKind::Removed | ActivityKind::Ghost => {
                    let name = d.get("member").and_then(Value::as_str).unwrap_or("").to_string();
                    (vec![], vec![Share { name, amount: 0 }])
                }
                ActivityKind::Assigned => {
                    let s = |k: &str| d.get(k).and_then(Value::as_str).unwrap_or("").to_string();
                    (vec![Share { name: s("to"), amount: 0 }], vec![Share { name: s("member"), amount: 0 }])
                }
            };
            let total = paid_by.iter().map(|s| s.amount).sum();
            // (several heads that all delete it: two people did, before their phones met)
            let voided = heads.iter().all(|h| h.entry.kind.starts_with("VOID"));
            let counts = !voided && !conflicted.contains(&obj);
            let mine = |s: &[Share]| s.iter().filter(|x| x.name == me).map(|x| x.amount).sum::<i64>();
            let my_delta = if counts && matches!(kind, ActivityKind::Expense | ActivityKind::Payment) { mine(&paid_by) - mine(&owed_by) } else { 0 };
            let latest = hist.iter().max_by_key(|e| e.entry.time).copied().unwrap_or(head);
            let edited = hist.len() > 1;
            let shown_at = added_ms(&obj, first);
            let (has_it, not_yet) = held.iter().partition::<Vec<_>, _>(|(_, h)| heads.iter().all(|e| g.replica.holds(h, &e.id)));
            let names = |v: Vec<(&String, _)>| v.into_iter().map(|(n, _)| n.clone()).collect();
            let items = if matches!(kind, ActivityKind::Expense) { items_of(d, &gh) } else { vec![] };
            let date = if matches!(kind, ActivityKind::Expense) { date_of(d) } else { None };
            activity.push(Activity {
                kind,
                note: note_of(d),
                total,
                paid_by,
                owed_by,
                author: mem.get(&latest.entry.author).cloned().unwrap_or_default(),
                created_by: mem.get(&first.entry.author).cloned().unwrap_or_default(),
                created_ms: shown_at,
                brought_ms: bring::is_brought(&obj).then_some(first.entry.time),
                by_agent: agents.contains_key(&latest.entry.author),
                handed,
                items,
                date,
                time_ms: if edited { latest.entry.time } else { shown_at },
                edited,
                voided,
                conflicted: conflicted.contains(&obj),
                flagged_duplicate: dup_objs.contains(&obj),
                my_delta,
                has_it: names(has_it),
                not_yet: names(not_yet),
                obj,
            });
        }
        activity.sort_by(|a, b| b.time_ms.cmp(&a.time_ms).then(a.obj.cmp(&b.obj)));

        let joins = if g.is_creator() { inner.store.joins(&gid)? } else { vec![] };

        let counted = counted(g, &st.conflicts);
        let my = person_ledger(&counted, &me, &me, st.net.get(&me).copied().unwrap_or(0));
        let rows = inner.store.syncs(&gid)?;
        let syncs = rows
            .iter()
            .map(|r| SyncRecord { name: peer_name(&mem, r), at_ms: r.at_ms, sent: r.sent as u32, received: r.received as u32, via: r.via.clone() })
            .collect();
        let fp_now = inner.fingerprint(&gid)?;
        let peers = st
            .net
            .keys()
            .filter(|name| !matches!(gh.get(*name), Some(None))) // ghosts have no phone to sync with
            .map(|name| {
                if *name == me {
                    return MemberSync { name: name.clone(), status: SyncStatus::Me, last_ms: 0, via: None };
                }
                // Newest sync with any of this person's keys (rows come newest first).
                match rows.iter().find(|r| peer_name(&mem, r) == *name) {
                    None => MemberSync { name: name.clone(), status: SyncStatus::Never, last_ms: 0, via: None },
                    Some(r) => {
                        // (or, whichever way it was learned, they have all there is here)
                        let agree = (!r.fp.is_empty() && r.fp == r.peer_fp && r.fp == fp_now)
                            || held.get(name).is_some_and(|h| g.replica.heads_all().iter().all(|id| g.replica.holds(h, id)));
                        MemberSync {
                            name: name.clone(),
                            status: if agree { SyncStatus::InSync } else { SyncStatus::Behind },
                            last_ms: r.at_ms,
                            via: Some(r.via.clone()),
                        }
                    }
                }
            })
            .collect();
        Ok(GroupDetail {
            summary: inner.summary(g)?,
            creator_name: g.row.creator_name.clone(),
            members: {
                let gone = g.replica.removed_members();
                st.net
                    .iter()
                    .map(|(n, v)| MemberBalance { name: n.clone(), net: *v, is_me: *n == me, removed: gone.contains(n), ghost: matches!(gh.get(n), Some(None)) })
                    .collect()
            },
            activity,
            duplicates: st.duplicates.iter().map(|d| d.to_vec()).collect(),
            suggestions: money::settle_suggestions(&st.net).into_iter().map(|(from, to, amount)| Settlement { from, to, amount }).collect(),
            join_requests: joins
                .into_iter()
                .map(|j| JoinRequest { is_ghost: matches!(gh.get(&j.name), Some(None)), name: j.name, key: j.key, at_ms: j.at_ms })
                .collect(),
            waiting: g.replica.waiting_count() as u32,
            newer_version: {
                let keys = g.replica.member_keys();
                let mut names: Vec<String> = g.replica.newer_authors().iter().filter_map(|k| keys.get(k).cloned()).collect();
                names.sort();
                names.dedup();
                names
            },
            me: my,
            syncs,
            peers,
            notes: {
                notes.sort_by_key(|n| std::cmp::Reverse(n.time_ms));
                notes
            },
            ghosts: gh.iter().map(|(n, to)| GhostInfo { name: n.clone(), assigned_to: to.clone() }).collect(),
        })
    }

    /// Any member's ledger: totals, the items behind them, and their direct balances.
    pub fn ledger(&self, gid: String, name: String) -> Result<PersonLedger> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let st = g.replica.state();
        let net = *st.net.get(&name).ok_or_else(|| invalid("No such member"))?;
        Ok(person_ledger(&counted(g, &st.conflicts), &name, &g.me(), net))
    }

    /// Every version of one object, oldest first — for the conflict / edit-history screen.
    pub fn history(&self, gid: String, obj: String) -> Result<Vec<HistoryItem>> {
        let inner = self.lock();
        let g = inner.group(&gid)?;
        let mem = g.replica.member_keys();
        let heads: HashSet<String> = g.replica.object_heads().get(&obj).into_iter().flatten().map(|e| e.id.clone()).collect();
        Ok(g.replica
            .object_history(&obj)
            .into_iter()
            .map(|e| {
                let d = &e.entry.data;
                let (paid_by, owed_by) = if e.entry.kind.ends_with("PAY") && !e.entry.kind.starts_with("VOID") {
                    let amount = d.get("amount").and_then(Value::as_i64).unwrap_or(0);
                    let s = |k: &str| d.get(k).and_then(Value::as_str).unwrap_or("").to_string();
                    (vec![Share { name: s("from"), amount }], vec![Share { name: s("to"), amount }])
                } else {
                    (shares_of(d.get("paid_by")), shares_of(d.get("owed_by")))
                };
                HistoryItem {
                    id: e.id.clone(),
                    kind: e.entry.kind.clone(),
                    author: mem.get(&e.entry.author).cloned().unwrap_or_default(),
                    time_ms: e.entry.time,
                    note: note_of(d),
                    paid_by,
                    owed_by,
                    is_head: heads.contains(&e.id),
                    items: items_of(d, &BTreeMap::new()),
                    date: date_of(d),
                }
            })
            .collect())
    }
}

impl Ledger {
    pub(crate) fn lock(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|p| p.into_inner())
    }

    #[allow(clippy::too_many_arguments)]
    fn write_expense(&self, gid: &str, kind: &str, obj: &str, note: Option<String>, paid_by: Vec<Share>, owed_by: Vec<Share>, date: Option<String>) -> Result<()> {
        let (paid, owed, note, date) = (side(&paid_by)?, side(&owed_by)?, clean_note(note)?, clean_date(date)?);
        let (a, b): (i64, i64) = (paid.iter().map(|s| s.amount).sum(), owed.iter().map(|s| s.amount).sum());
        if a != b {
            return Err(invalid(format!("Paid ({}) and split ({}) don't add up", money::format_paise(a), money::format_paise(b))));
        }
        let mut data = BTreeMap::from([("paid_by".to_string(), side_json(&paid)), ("owed_by".to_string(), side_json(&owed))]);
        if let Some(n) = note {
            data.insert("note".into(), json!(n));
        }
        if let Some(t) = date {
            data.insert("date".into(), json!(t));
        }
        self.lock().submit(gid, kind, obj, data, if kind == "EXPENSE" { "This expense" } else { "This edit" })
    }

    #[allow(clippy::too_many_arguments)]
    fn write_itemised(&self, gid: &str, kind: &str, obj: &str, note: Option<String>, paid_by: Vec<Share>, items: Vec<SubItem>, date: Option<String>) -> Result<()> {
        let date = clean_date(date)?;
        let items = clean_items(items)?;
        if items.is_empty() {
            return Err(invalid("Add at least one subitem"));
        }
        let owed_by: Vec<Share> = items.iter().flat_map(|it| it.owed_by.iter().cloned()).collect();
        let (paid, owed, note) = (side(&paid_by)?, side(&owed_by)?, clean_note(note)?);
        let (a, b): (i64, i64) = (paid.iter().map(|s| s.amount).sum(), owed.iter().map(|s| s.amount).sum());
        if a != b {
            return Err(invalid(format!("Paid ({}) and the subitems ({}) don't add up", money::format_paise(a), money::format_paise(b))));
        }
        let mut data = BTreeMap::from([
            ("paid_by".to_string(), side_json(&paid)),
            ("owed_by".to_string(), side_json(&owed)),
            ("items".to_string(), items_json(&items)),
        ]);
        if let Some(n) = note {
            data.insert("note".into(), json!(n));
        }
        if let Some(t) = date {
            data.insert("date".into(), json!(t));
        }
        self.lock().submit(gid, kind, obj, data, if kind == "EXPENSE" { "This expense" } else { "This edit" })
    }

    #[allow(clippy::too_many_arguments)]
    fn write_payment(&self, gid: &str, kind: &str, obj: &str, from: String, to: String, amount: i64, note: Option<String>) -> Result<()> {
        if from == to {
            return Err(invalid("Pick two different people"));
        }
        if amount <= 0 {
            return Err(invalid("Amount must be more than zero"));
        }
        let mut data = BTreeMap::from([("from".to_string(), json!(from)), ("to".to_string(), json!(to)), ("amount".to_string(), json!(amount))]);
        if let Some(n) = clean_note(note)? {
            data.insert("note".into(), json!(n));
        }
        self.lock().submit(gid, kind, obj, data, if kind == "PAY" { "This payment" } else { "This edit" })
    }
}

/// When an item was added, for listing it; for one brought over from another app, its day.
fn added_ms(obj: &str, first: &Envelope) -> i64 {
    bring::shown_ms(obj, first.entry.time).unwrap_or(first.entry.time)
}

/// Expenses and payments that count toward balances (not voided, not in conflict),
/// as their current version.
struct Counted {
    exp: Vec<CItem>,
    pay: Vec<CItem>,
}

struct CItem {
    obj: String,
    note: Option<String>,
    time_ms: i64,
    date: Option<String>,
    paid: money::Side,
    owed: money::Side,
}

fn counted(g: &Group, conflicts: &[String]) -> Counted {
    let mut out = Counted { exp: vec![], pay: vec![] };
    let gh = g.replica.ghost_members();
    let fold = |v: Vec<Share>| fold_shares(v, &gh).into_iter().map(|s| (s.name, s.amount)).collect::<money::Side>();
    for (obj, heads) in g.replica.object_heads() {
        let head = heads[0];
        if conflicts.contains(&obj) || head.entry.kind.starts_with("VOID") {
            continue;
        }
        let d = &head.entry.data;
        let hist = g.replica.object_history(&obj);
        let time_ms = hist.first().map_or(0, |e| added_ms(&obj, e));
        match head.entry.kind.as_str() {
            "EXPENSE" | "CORRECT" => {
                out.exp.push(CItem { note: note_of(d), time_ms, date: date_of(d), paid: fold(shares_of(d.get("paid_by"))), owed: fold(shares_of(d.get("owed_by"))), obj });
            }
            "PAY" | "CORRECT_PAY" => {
                let amount = d.get("amount").and_then(Value::as_i64).unwrap_or(0);
                let s = |k: &str| d.get(k).and_then(Value::as_str).unwrap_or("").to_string();
                let (paid, owed) = (fold(vec![Share { name: s("from"), amount }]), fold(vec![Share { name: s("to"), amount }]));
                if paid[0].0 != owed[0].0 {
                    // a payment between a ghost and the member it was assigned to nets to nothing
                    // one brought over from another app has a day and no time of its own
                    let date = hist.first().and_then(|e| bring::day_of(&obj, e.entry.time));
                    out.pay.push(CItem { note: note_of(d), time_ms, date, paid, owed, obj });
                }
            }
            _ => {}
        }
    }
    out.exp.sort_by_key(|c| std::cmp::Reverse(c.time_ms));
    out.pay.sort_by_key(|c| std::cmp::Reverse(c.time_ms));
    out
}

/// What's still open: the expenses and payments since everyone in the group was last at zero.
/// Before that nobody owed anyone, though item by item their debts may have gone round in a
/// circle (A owes B, B owes C, C owes A), which nobody should be asked to pay.
fn since_settled(c: &Counted) -> (Vec<&CItem>, Vec<&CItem>) {
    let mut all: Vec<&CItem> = c.exp.iter().chain(&c.pay).collect();
    all.sort_by(|a, b| a.time_ms.cmp(&b.time_ms).then(a.obj.cmp(&b.obj)));
    let mut net: BTreeMap<&str, i64> = BTreeMap::new();
    let (mut open, mut done) = (0usize, HashSet::new());
    let mut run = Vec::new();
    for it in all {
        for (who, by) in it.paid.iter().map(|x| (&x.0, x.1)).chain(it.owed.iter().map(|x| (&x.0, -x.1))) {
            let n = net.entry(who).or_default();
            let was = *n != 0;
            *n += by;
            match (was, *n != 0) {
                (false, true) => open += 1,
                (true, false) => open -= 1,
                _ => {}
            }
        }
        run.push(it.obj.as_str());
        if open == 0 {
            done.extend(run.drain(..));
        }
    }
    let open = |i: &&CItem| !done.contains(i.obj.as_str());
    (c.exp.iter().filter(open).collect(), c.pay.iter().filter(open).collect())
}

fn person_ledger(c: &Counted, name: &str, me: &str, net: i64) -> PersonLedger {
    let part = |side: &money::Side| side.iter().filter(|x| x.0 == name).map(|x| x.1).sum::<i64>();
    let line = |it: &CItem, kind: ActivityKind, amount: i64, with: Option<String>| LedgerLine {
        obj: it.obj.clone(),
        kind,
        note: it.note.clone(),
        time_ms: it.time_ms,
        date: it.date.clone(),
        amount,
        total: it.paid.iter().map(|x| x.1).sum(),
        with_name: with,
    };
    let paid_items: Vec<LedgerLine> = c.exp.iter().filter(|e| part(&e.paid) > 0).map(|e| line(e, ActivityKind::Expense, part(&e.paid), None)).collect();
    let share_items: Vec<LedgerLine> = c.exp.iter().filter(|e| part(&e.owed) > 0).map(|e| line(e, ActivityKind::Expense, part(&e.owed), None)).collect();
    let sent_items: Vec<LedgerLine> =
        c.pay.iter().filter(|p| p.paid[0].0 == name).map(|p| line(p, ActivityKind::Payment, p.paid[0].1, Some(p.owed[0].0.clone()))).collect();
    let received_items: Vec<LedgerLine> =
        c.pay.iter().filter(|p| p.owed[0].0 == name).map(|p| line(p, ActivityKind::Payment, p.paid[0].1, Some(p.paid[0].0.clone()))).collect();

    // Direct balances with everyone else, keeping the items they're made of.
    let (exp, pay) = since_settled(c);
    let exps: Vec<(money::Side, money::Side)> = exp.iter().map(|e| (e.paid.clone(), e.owed.clone())).collect();
    let pays: Vec<(String, String, i64)> = pay.iter().map(|p| (p.paid[0].0.clone(), p.owed[0].0.clone(), p.paid[0].1)).collect();
    let mut per: BTreeMap<String, Vec<PairLine>> = BTreeMap::new();
    for k in money::contributions(&exps, &pays) {
        let (other, amount) = if k.creditor == name {
            (k.debtor, k.amount)
        } else if k.debtor == name {
            (k.creditor, -k.amount)
        } else {
            continue;
        };
        let (it, kind) = match k.source {
            money::Source::Expense(i) => (exp[i], ActivityKind::Expense),
            money::Source::Payment(i) => (pay[i], ActivityKind::Payment),
        };
        per.entry(other).or_default().push(PairLine { obj: it.obj.clone(), kind, note: it.note.clone(), time_ms: it.time_ms, date: it.date.clone(), amount });
    }
    let (mut i_owe, mut owed_to_me) = (Vec::new(), Vec::new());
    for (other, mut lines) in per {
        let sum: i64 = lines.iter().map(|l| l.amount).sum();
        lines.sort_by_key(|l| std::cmp::Reverse(l.time_ms));
        match sum.cmp(&0) {
            std::cmp::Ordering::Greater => owed_to_me.push(PairBalance { name: other, amount: sum, lines }),
            std::cmp::Ordering::Less => i_owe.push(PairBalance { name: other, amount: -sum, lines }),
            std::cmp::Ordering::Equal => {}
        }
    }
    i_owe.sort_by(|a, b| b.amount.cmp(&a.amount).then(a.name.cmp(&b.name)));
    owed_to_me.sort_by(|a, b| b.amount.cmp(&a.amount).then(a.name.cmp(&b.name)));
    PersonLedger {
        name: name.to_string(),
        is_me: name == me,
        paid: paid_items.iter().map(|l| l.amount).sum(),
        share: share_items.iter().map(|l| l.amount).sum(),
        sent: sent_items.iter().map(|l| l.amount).sum(),
        received: received_items.iter().map(|l| l.amount).sum(),
        net,
        paid_items,
        share_items,
        sent_items,
        received_items,
        i_owe,
        owed_to_me,
    }
}

// ---- money helpers for the UI (integers only) ----

#[uniffi::export]
pub fn parse_amount(text: String) -> Option<i64> {
    money::parse_paise(&text)
}

#[uniffi::export]
pub fn format_amount(paise: i64) -> String {
    money::format_paise(paise)
}

/// The group an invite is to, or nothing when it's damaged or was cut short.
#[uniffi::export]
pub fn invite_group(invite: String) -> Option<String> {
    Invite::decode(&invite).map(|i| clean_name(&i.name).unwrap_or_else(|_| "Group".into()))
}

/// Split `total` across `names` by integer `weights` (all 1 = equal split). Shares sum
/// exactly to `total`; names come back sorted.
#[uniffi::export]
pub fn split_amount(total: i64, names: Vec<String>, weights: Vec<i64>) -> Result<Vec<Share>> {
    let mut pairs: Vec<(String, i64)> = names.into_iter().zip(weights).collect();
    pairs.sort();
    pairs.dedup_by(|a, b| a.0 == b.0);
    let (n, w): (Vec<String>, Vec<i64>) = pairs.into_iter().unzip();
    money::split_weighted(total, &n, &w)
        .map(|v| v.into_iter().map(|(name, amount)| Share { name, amount }).collect())
        .ok_or_else(|| invalid("Can't split that"))
}


#[cfg(test)]
mod tests {
    use super::*;

    fn temp_ledger(dir: &tempfile::TempDir, name: &str) -> Arc<Ledger> {
        Ledger::open(dir.path().join(name).to_string_lossy().to_string()).unwrap()
    }

    /// The creator deletes the group, then rejoins from a friend's invite: still the creator.
    #[test]
    fn a_creator_who_deleted_the_group_can_rejoin_as_themself() {
        let dir = tempfile::tempdir().unwrap();
        let (a, b) = (temp_ledger(&dir, "a.db"), temp_ledger(&dir, "b.db"));
        let gid = a.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
        b.join_group(a.invite_code(gid.clone()).unwrap(), "bala".into()).unwrap();
        a.accept_member_card(b.member_card(gid.clone()).unwrap()).unwrap();
        b.import_updates(a.export_updates(gid.clone()).unwrap()).unwrap();
        a.leave_group(gid.clone()).unwrap();
        a.join_group(b.invite_code(gid.clone()).unwrap(), "anything".into()).unwrap();
        a.import_updates(b.export_updates(gid.clone()).unwrap()).unwrap();
        let g = a.groups().unwrap().remove(0);
        assert!(g.is_creator && g.is_member);
        assert_eq!(g.my_name, "asha");
        a.add_ghost(gid, "chirag".into()).unwrap();
    }

    /// A save that can't reach the disk (full, say) must leave nothing behind in memory:
    /// otherwise the next entry is built on one that isn't stored, and both vanish on restart.
    #[test]
    fn a_failed_save_leaves_no_trace() {
        let dir = tempfile::tempdir().unwrap();
        let l = temp_ledger(&dir, "a.db");
        let gid = l.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
        let one = |amount| vec![Share { name: "asha".into(), amount }];
        l.add_expense(gid.clone(), Some("kept".into()), one(100), one(100)).unwrap();
        l.lock().store.fail_writes(true);
        assert!(l.add_expense(gid.clone(), Some("lost".into()), one(200), one(200)).is_err());
        l.lock().store.fail_writes(false);
        assert_eq!(l.detail(gid.clone()).unwrap().activity.len(), 1, "the failed one isn't shown as saved");
        l.add_expense(gid.clone(), Some("next".into()), one(300), one(300)).unwrap();
        drop(l);
        let notes: HashSet<String> = temp_ledger(&dir, "a.db").detail(gid).unwrap().activity.into_iter().filter_map(|a| a.note).collect();
        assert_eq!(notes, HashSet::from(["kept".to_string(), "next".to_string()]));
    }

    /// What's stored is never reported as not saved: the same expense would be put in again.
    #[test]
    fn a_save_that_only_misses_the_groups_place_in_the_list_is_a_save() {
        let dir = tempfile::tempdir().unwrap();
        let l = temp_ledger(&dir, "a.db");
        let gid = l.create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(5));
        l.lock().store.fail_active();
        let one = vec![Share { name: "asha".into(), amount: 100 }];
        l.add_expense(gid.clone(), Some("tea".into()), one.clone(), one).unwrap();
        assert_eq!(l.detail(gid.clone()).unwrap().activity.len(), 1);
        drop(l);
        assert_eq!(temp_ledger(&dir, "a.db").detail(gid).unwrap().activity.len(), 1);
    }

    /// A phone with the app from before requests could be dismissed for good.
    #[test]
    fn a_database_from_an_older_version_opens() {
        let dir = tempfile::tempdir().unwrap();
        let gid = temp_ledger(&dir, "a.db").create_group("Trip".into(), "asha".into(), "INR".into()).unwrap();
        let key = "a".repeat(64);
        {
            let c = rusqlite::Connection::open(dir.path().join("a.db")).unwrap();
            c.execute_batch("ALTER TABLE join_requests DROP COLUMN dismissed; DROP TABLE peer_heads; DROP TABLE pay_ids; PRAGMA user_version = 7;").unwrap();
            c.execute("INSERT INTO join_requests(group_id, key, name, at_ms) VALUES (?1, ?2, 'bala', 5)", [&gid, &key]).unwrap();
        }
        let l = temp_ledger(&dir, "a.db");
        let asked = |l: &Ledger| l.detail(gid.clone()).unwrap().join_requests.len();
        assert_eq!(asked(&l), 1, "a request from before still waits for an answer");
        l.dismiss_join(gid.clone(), key).unwrap();
        drop(l);
        assert_eq!(asked(&temp_ledger(&dir, "a.db")), 0);
    }

    /// An entry stamped a year ahead (a peer's clock, or a deliberate attempt to stay on
    /// top) counts as arriving now, and stays at that time: later activity elsewhere wins.
    #[test]
    fn a_future_dated_entry_cannot_keep_a_group_on_top() {
        let dir = tempfile::tempdir().unwrap();
        let l = temp_ledger(&dir, "a.db");
        let a = l.create_group("A".into(), "me".into(), "INR".into()).unwrap();
        let b = l.create_group("B".into(), "me".into(), "INR".into()).unwrap();
        let year = 365 * 24 * 3600 * 1000_i64;
        {
            let mut inner = l.lock();
            let g = inner.group_mut(&a).unwrap();
            let data = BTreeMap::from([("paid_by".to_string(), json!([["me", 100]])), ("owed_by".to_string(), json!([["me", 100]]))]);
            let env = g.replica.make(&g.key, &g.pk, "EXPENSE", "e-future", data, now_ms() + year);
            assert!(matches!(g.replica.receive(env), ReceiveResult::Stored));
            inner.persist(&a).unwrap();
        }
        let active = |gid: &str| l.groups().unwrap().into_iter().find(|g| g.id == gid).unwrap().last_active_ms;
        let t = active(&a);
        assert!(t <= now_ms(), "clamped to arrival");
        std::thread::sleep(std::time::Duration::from_millis(5));
        l.add_expense(b.clone(), Some("tea".into()), vec![Share { name: "me".into(), amount: 50 }], vec![Share { name: "me".into(), amount: 50 }]).unwrap();
        assert_eq!(l.groups().unwrap()[0].id, b, "newer real activity goes above it");
        assert_eq!(active(&a), t, "and the clamped time doesn't creep forward");
        // reopening keeps the stored time
        drop(l);
        let l = temp_ledger(&dir, "a.db");
        assert_eq!(l.groups().unwrap()[0].id, b);
    }
}

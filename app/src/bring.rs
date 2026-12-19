//! Bringing a group over from another app. A plugin reads that app's file and hands over plain
//! items; this checks them like anything typed and makes a group of them. It knows nothing
//! about where they came from but its name.
//!
//! An entry's signed time is always when it was really added. The day an item happened travels
//! in its id, so every phone in the group lists it in its place, with the plugin or without.

use crate::ledger::{clean_currency, clean_date, clean_name, clean_note, group_id, invalid, not_allowed, now_ms, pk_of, random32, random_obj, side, side_json, DacError, Group, Ledger, Share, NAME_MAX};
use crate::store::{to_wire, GroupRow};
use crate::sync::ENTRY_MAX;
use ed25519_dalek::SigningKey;
use ledger_core::replica::{day_number, ReceiveResult, Replica, DAY_MS, MAX_AMOUNT};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashSet};

type Result<T> = std::result::Result<T, DacError>;

const MAX_ITEMS: usize = 20_000;
const MAX_PEOPLE: usize = 200;

/// Ids of items brought over: "br-<yyyymmdd>-<row>-<random>"; zeros for no date.
const OBJ: &str = "br-";

/// An expense, or (`payment`) money handed from the one in `paid_by` to the one in `owed_by`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BroughtItem {
    pub note: Option<String>,
    /// "YYYY-MM-DD", when it's known.
    pub day: Option<String>,
    pub payment: bool,
    pub paid_by: Vec<Share>,
    pub owed_by: Vec<Share>,
}

/// One group to make. A group has one currency, so a file with two makes two.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BroughtGroup {
    pub currency: String,
    pub people: Vec<String>,
    /// Oldest first.
    pub items: Vec<BroughtItem>,
}

pub(crate) fn obj_id(day: Option<&str>, row: usize, random: &str) -> String {
    format!("{OBJ}{}-{row:05}-{random}", day.map_or_else(|| "00000000".to_string(), |d| d.replace('-', "")))
}

/// For an item brought over, the moment to show it at: its day, in the order it came in.
/// `added` is the entry's own signed time, which a day it claims can never be later than.
pub(crate) fn shown_ms(obj: &str, added: i64) -> Option<i64> {
    let rest = obj.strip_prefix(OBJ)?;
    let (day, rest) = (rest.get(..8)?, rest.get(8..)?.strip_prefix('-')?);
    let row: i64 = rest.get(..5)?.parse().ok()?;
    let n = day_number(&format!("{}-{}-{}", day.get(..4)?, day.get(4..6)?, day.get(6..)?));
    // 10:30 UTC is the same calendar day from Hawaii to New Zealand. Items go down the day a
    // few milliseconds apart, so even the longest file doesn't leave it.
    Some(n.map_or(added, |n| (n * DAY_MS + 37_800_000 + row * 10).min(added)))
}

/// The day an item brought over happened ("YYYY-MM-DD"), if its id gives a real one that isn't
/// later than when it was `added`.
pub(crate) fn day_of(obj: &str, added: i64) -> Option<String> {
    let day = obj.strip_prefix(OBJ)?.get(..8)?;
    let iso = format!("{}-{}-{}", day.get(..4)?, day.get(4..6)?, day.get(6..)?);
    day_number(&iso).filter(|n| n * DAY_MS <= added + DAY_MS).map(|_| iso)
}

pub(crate) fn is_brought(obj: &str) -> bool {
    obj.starts_with(OBJ)
}

/// "3 May 2024"
fn long_day(iso: &str) -> String {
    const M: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
    let m = iso.get(5..7).and_then(|m| m.parse::<usize>().ok()).filter(|m| (1..=12).contains(m)).unwrap_or(1);
    format!("{} {} {}", iso.get(8..).unwrap_or("").trim_start_matches('0'), M[m - 1], iso.get(..4).unwrap_or(""))
}

/// A group holding `g`'s history, made by this phone, not yet stored. Everyone else starts
/// as somebody without the app; a friend who joins under the same name takes theirs over.
fn build(g: &BroughtGroup, source: &str, group_name: String, me: &str, my_name: &str, now: i64) -> Result<Group> {
    if g.items.is_empty() {
        return Err(invalid("There's nothing to bring over"));
    }
    if g.items.len() > MAX_ITEMS || g.people.len() > MAX_PEOPLE {
        return Err(invalid(format!("A group can be brought over with up to {MAX_ITEMS} items and {MAX_PEOPLE} people")));
    }
    let seed = random32();
    let key = SigningKey::from_bytes(&seed);
    let pk = pk_of(&key);
    let row = GroupRow {
        id: group_id(&pk),
        name: group_name,
        creator_pk: pk.clone(),
        creator_name: my_name.to_string(),
        my_name: my_name.to_string(),
        my_seed: seed,
        secret: random32(),
        created_ms: now,
        archived: false,
        currency: clean_currency(&g.currency)?,
        pinned_ms: 0,
        active_ms: now,
    };
    let mut replica = Replica::new(pk.clone(), my_name.to_string(), row.id.clone());
    let mut put = |kind: &str, obj: &str, data: BTreeMap<String, Value>| {
        let env = replica.make(&key, &pk, kind, obj, data, now);
        // (as in Inner::submit: one that big would stop the group ever syncing nearby)
        if to_wire(&env).0.len() > ENTRY_MAX {
            return Err(invalid("An expense in there is split among too many people"));
        }
        if replica.receive(env) == ReceiveResult::Stored { Ok(()) } else { Err(not_allowed("Part of that file")) }
    };
    let called = |v: &[Share]| -> Result<Vec<Share>> {
        if v.iter().any(|s| s.amount > MAX_AMOUNT) {
            return Err(invalid("An amount in there is too large"));
        }
        side(&v.iter().map(|s| Share { name: if s.name == me { my_name.to_string() } else { s.name.clone() }, amount: s.amount }).collect::<Vec<_>>())
    };

    let mut taken = HashSet::from([my_name.to_lowercase()]);
    for p in g.people.iter().filter(|p| *p != me) {
        let p = clean_name(p)?;
        if !taken.insert(p.to_lowercase()) {
            return Err(invalid(format!("{p} is someone else in this group; pick another name")));
        }
        put("ADD_GHOST", &random_obj("g"), BTreeMap::from([("member".to_string(), json!(p))]))?;
    }
    let (mut payments, mut days) = (0usize, Vec::new());
    for (i, r) in g.items.iter().enumerate() {
        let day = clean_date(r.day.clone())?;
        let obj = obj_id(day.as_deref(), i, &random_obj("")[1..9]);
        let (paid, owed) = (called(&r.paid_by)?, called(&r.owed_by)?);
        let mut data = BTreeMap::new();
        if let Some(n) = clean_note(r.note.clone())? {
            data.insert("note".to_string(), json!(n));
        }
        if r.payment {
            let ([from], [to]) = (&paid[..], &owed[..]) else { return Err(invalid("A payment is from one person to one other")) };
            if from.amount != to.amount {
                return Err(invalid("A payment in there doesn't add up"));
            }
            data.insert("from".to_string(), json!(from.name));
            data.insert("to".to_string(), json!(to.name));
            data.insert("amount".to_string(), json!(from.amount));
            put("PAY", &obj, data)?;
            payments += 1;
        } else {
            data.insert("paid_by".to_string(), side_json(&paid));
            data.insert("owed_by".to_string(), side_json(&owed));
            if let Some(d) = &day {
                data.insert("date".to_string(), json!(d));
            }
            put("EXPENSE", &obj, data)?;
        }
        days.extend(day);
    }
    // on the notes board, where everyone who joins later can see where all this came from
    let count = |n: usize, one: &str| if n == 1 { format!("1 {one}") } else { format!("{n} {one}s") };
    let mut text = format!("Brought over from {source}: {} and {}", count(g.items.len() - payments, "expense"), count(payments, "payment"));
    if let (Some(a), Some(b)) = (days.iter().min(), days.iter().max()) {
        text += &if a == b { format!(", {}", long_day(a)) } else { format!(", {} to {}", long_day(a), long_day(b)) };
    }
    put("NOTE", &random_obj("n"), BTreeMap::from([("text".to_string(), json!(text + "."))]))?;
    Ok(Group { row, key, pk, replica })
}

#[uniffi::export]
impl Ledger {
    /// Makes new groups from another app's (`source`, as people know it): all of them or, if
    /// anything goes wrong, none. The first is called `name`, the rest get their currency added.
    /// `me` is who this phone's owner is among the people, `my_name` what they're called in the
    /// group. Returns the groups' ids in the order given.
    pub fn bring_over(&self, source: String, name: String, me: String, my_name: String, groups: Vec<BroughtGroup>) -> Result<Vec<String>> {
        let (source, name, my_name) = (clean_name(&source)?, clean_name(&name)?, clean_name(&my_name)?);
        if groups.is_empty() {
            return Err(invalid("There's nothing to bring over"));
        }
        // built and checked before anything is stored, and without holding up the rest of the app
        let (mut made, now) = (Vec::new(), now_ms());
        for (i, g) in groups.iter().enumerate() {
            let title = if i > 0 { name.chars().take(NAME_MAX - 4).collect::<String>().trim_end().to_string() + " " + &g.currency } else { name.clone() };
            // (a millisecond apart, so they're listed in this order)
            made.push(build(g, &source, title, &me, &my_name, now - i as i64)?);
        }
        let mut inner = self.lock();
        let mut done: Vec<String> = Vec::new();
        for g in made {
            let id = g.row.id.clone();
            let stored = inner.store.insert_group(&g.row).map_err(DacError::from).and_then(|_| {
                inner.groups.insert(id.clone(), g);
                inner.persist(&id)
            });
            done.push(id);
            if let Err(e) = stored {
                for id in &done {
                    inner.groups.remove(id);
                    let _ = inner.store.delete_group(id);
                }
                return Err(e);
            }
        }
        Ok(done)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// An entry travels whole in one frame, so one too big for it is refused before it's made.
    #[test]
    fn nothing_too_big_to_sync_comes_over() {
        let dir = tempfile::tempdir().unwrap();
        let l = Ledger::open(dir.path().join("a.db").to_string_lossy().to_string()).unwrap();
        // the longest names there can be, everyone both paying and owing
        let names: Vec<String> = (0..MAX_PEOPLE).map(|i| format!("{i:03}{}", "\u{1F600}".repeat(NAME_MAX - 3))).collect();
        let all = |n: usize| names[..n].iter().map(|x| Share { name: x.clone(), amount: 5_000_000_000 }).collect::<Vec<_>>();
        let bring = |n: usize| {
            let item = BroughtItem { note: None, day: None, payment: false, paid_by: all(n), owed_by: all(n) };
            l.bring_over("Elsewhere".into(), "Everyone".into(), names[0].clone(), "Asha".into(), vec![BroughtGroup { currency: "INR".into(), people: names.clone(), items: vec![item] }])
        };
        assert!(bring(MAX_PEOPLE).unwrap_err().to_string().contains("too many people"));
        assert!(l.groups().unwrap().is_empty());
        assert_eq!(bring(100).unwrap().len(), 1);
    }

    /// The phone fills up halfway: no group is left, in memory or after a restart.
    #[test]
    fn it_comes_over_whole_or_not_at_all() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.db").to_string_lossy().to_string();
        let l = Ledger::open(path.clone()).unwrap();
        let s = |n: &str, amount| Share { name: n.into(), amount };
        let item = BroughtItem { note: None, day: None, payment: false, paid_by: vec![s("Asha", 900)], owed_by: vec![s("Bala", 900)] };
        let g = BroughtGroup { currency: "INR".into(), people: vec!["Asha".into(), "Bala".into()], items: vec![item] };
        let go = || l.bring_over("Elsewhere".into(), "Goa".into(), "Asha".into(), "Asha".into(), vec![g.clone()]);
        l.lock().store.fail_writes(true);
        assert!(go().is_err());
        l.lock().store.fail_writes(false);
        assert!(l.groups().unwrap().is_empty());
        go().unwrap();
        assert_eq!(l.groups().unwrap().len(), 1);
        drop(l);
        assert_eq!(Ledger::open(path).unwrap().groups().unwrap().len(), 1);
    }

    #[test]
    fn an_item_is_shown_on_its_day_and_never_later_than_it_was_added() {
        let added = day_number("2026-12-12").unwrap() * DAY_MS;
        let id = obj_id(Some("2024-05-03"), 12, "abcd");
        assert_eq!(id, "br-20240503-00012-abcd");
        assert_eq!(shown_ms(&id, added).unwrap().div_euclid(DAY_MS), day_number("2024-05-03").unwrap());
        assert!(shown_ms(&obj_id(Some("2024-05-03"), 13, "a"), added) > shown_ms(&id, added));
        assert_eq!(shown_ms(&obj_id(Some("2199-05-03"), 1, "a"), added), Some(added));
        assert_eq!(shown_ms(&obj_id(None, 1, "a"), added), Some(added));
        assert_eq!(day_of(&id, added).as_deref(), Some("2024-05-03"));
        assert_eq!(day_of(&obj_id(Some("2199-05-03"), 1, "a"), added), None);
        assert_eq!(day_of(&obj_id(None, 1, "a"), added), None);
        // ids nothing here made
        for odd in ["br-", "br-éééé", "br-2024", "br-20240503", "br-20240503-1", "e-1234"] {
            assert_eq!(shown_ms(odd, added), None, "{odd}");
        }
        for odd in ["br-", "br-éééé", "br-2024", "e-1234", "e-20240503"] {
            assert_eq!(day_of(odd, added), None, "{odd}");
        }
    }
}

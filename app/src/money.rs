//! Money is integer paise end to end. These helpers turn what a person types into
//! paise, split totals without losing or inventing a paisa, and suggest settlements.

use ledger_core::replica::MAX_AMOUNT;
use std::collections::BTreeMap;

/// "1,234.5" / "₹ 99" / "0.05" / "12,50" -> paise. At most two decimals; no floats involved.
pub fn parse_paise(input: &str) -> Option<i64> {
    let s: String = input.chars().filter(|c| !matches!(c, '₹' | ' ' | '_' | '\u{a0}' | '\u{202f}')).collect();
    // A comma with one or two digits after it, at the end and with no point anywhere, is a
    // decimal comma ("12,50", as typed where that's the custom). Digit groups always have
    // three digits after their comma, so "1,234" and "1,23,456" still read as grouping.
    let s = match s.rfind(',') {
        Some(i) if !s.contains('.') && (2..=3).contains(&(s.len() - i)) && s[i + 1..].bytes().all(|b| b.is_ascii_digit()) => {
            format!("{}.{}", &s[..i], &s[i + 1..])
        }
        _ => s,
    };
    let s: String = s.chars().filter(|c| *c != ',').collect();
    let (whole, frac) = match s.split_once('.') {
        Some((w, f)) => (w, f),
        None => (s.as_str(), ""),
    };
    if whole.is_empty() && frac.is_empty() {
        return None;
    }
    if !whole.bytes().all(|b| b.is_ascii_digit()) || !frac.bytes().all(|b| b.is_ascii_digit()) || frac.len() > 2 {
        return None;
    }
    let rupees: i64 = if whole.is_empty() { 0 } else { whole.parse().ok()? };
    let paise: i64 = format!("{frac:0<2}").parse().ok()?;
    let total = rupees.checked_mul(100)?.checked_add(paise)?;
    (total > 0 && total <= MAX_AMOUNT).then_some(total)
}

/// 12345678 -> "1,23,456.78" (Indian digit grouping), with a leading '-' if negative.
pub fn format_paise(paise: i64) -> String {
    let sign = if paise < 0 { "-" } else { "" };
    let p = paise.unsigned_abs();
    let (rupees, rem) = (p / 100, p % 100);
    let digits = rupees.to_string();
    let grouped = if digits.len() <= 3 {
        digits
    } else {
        let (head, last3) = digits.split_at(digits.len() - 3);
        let mut parts: Vec<&str> = Vec::new();
        let mut h = head;
        while h.len() > 2 {
            let (a, b) = h.split_at(h.len() - 2);
            parts.push(b);
            h = a;
        }
        if !h.is_empty() {
            parts.push(h);
        }
        parts.reverse();
        format!("{},{}", parts.join(","), last3)
    };
    format!("{sign}{grouped}.{rem:02}")
}

/// Split `total` across `weights` (all > 0) by largest remainder: shares sum to exactly
/// `total`, and leftover paise go to the largest fractional parts, ties to earlier names.
/// Equal split = all weights 1. Names must be sorted-unique (the protocol's encoding).
pub fn split_weighted(total: i64, names: &[String], weights: &[i64]) -> Option<Vec<(String, i64)>> {
    if names.is_empty() || names.len() != weights.len() || total <= 0 || weights.iter().any(|w| *w <= 0) {
        return None;
    }
    let wsum: i128 = weights.iter().map(|w| *w as i128).sum();
    let mut shares: Vec<(usize, i64, i128)> = weights
        .iter()
        .enumerate()
        .map(|(i, w)| {
            let exact = total as i128 * *w as i128;
            (i, (exact / wsum) as i64, exact % wsum)
        })
        .collect();
    let mut left = total - shares.iter().map(|s| s.1).sum::<i64>();
    let mut order: Vec<usize> = (0..shares.len()).collect();
    order.sort_by(|a, b| shares[*b].2.cmp(&shares[*a].2).then(a.cmp(b)));
    for i in order {
        if left == 0 {
            break;
        }
        shares[i].1 += 1;
        left -= 1;
    }
    let mut out: Vec<(String, i64)> = shares.into_iter().filter(|s| s.1 > 0).map(|s| (names[s.0].clone(), s.1)).collect();
    out.sort_by(|a, b| a.0.cmp(&b.0));
    Some(out)
}

/// Greedy settle-up: repeatedly pair the largest debtor with the largest creditor.
/// At most n-1 payments; returns (from, to, amount).
pub fn settle_suggestions(net: &BTreeMap<String, i64>) -> Vec<(String, String, i64)> {
    let mut cred: Vec<(String, i64)> = net.iter().filter(|(_, v)| **v > 0).map(|(k, v)| (k.clone(), *v)).collect();
    let mut debt: Vec<(String, i64)> = net.iter().filter(|(_, v)| **v < 0).map(|(k, v)| (k.clone(), -*v)).collect();
    let mut out = Vec::new();
    loop {
        cred.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        debt.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        let (Some(c), Some(d)) = (cred.first_mut(), debt.first_mut()) else { break };
        if c.1 == 0 || d.1 == 0 {
            break;
        }
        let x = c.1.min(d.1);
        out.push((d.0.clone(), c.0.clone(), x));
        c.1 -= x;
        d.1 -= x;
        cred.retain(|e| e.1 > 0);
        debt.retain(|e| e.1 > 0);
    }
    out
}

/// One side of an expense: (name, paise) pairs.
pub type Side = Vec<(String, i64)>;

/// Which counted item a debt came from (index into the expenses / payments slices).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    Expense(usize),
    Payment(usize),
}

/// One directed piece of debt: `debtor` owes `creditor` `amount` because of `source`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Contribution {
    pub source: Source,
    pub debtor: String,
    pub creditor: String,
    pub amount: i64,
}

/// Every directed debt, item by item. In each expense every debtor owes the payers in
/// proportion to what each paid; a payment from F to T counts as T owing F, which
/// cancels F's debt to T. Summed per pair this is [`pairwise`]; kept per item it
/// explains *how* a balance came about.
pub fn contributions(expenses: &[(Side, Side)], payments: &[(String, String, i64)]) -> Vec<Contribution> {
    let mut out = Vec::new();
    for (i, (paid, owed)) in expenses.iter().enumerate() {
        // Split each debtor's share over what every payer is *still* owed, so the parts
        // credited to each payer add up to exactly what they paid (no rounding drift).
        let mut left: BTreeMap<String, i64> = paid.iter().cloned().collect();
        for (debtor, amount) in owed {
            let open: Vec<(String, i64)> = left.iter().filter(|(_, v)| **v > 0).map(|(k, v)| (k.clone(), *v)).collect();
            let names: Vec<String> = open.iter().map(|p| p.0.clone()).collect();
            let weights: Vec<i64> = open.iter().map(|p| p.1).collect();
            for (payer, part) in split_weighted(*amount, &names, &weights).unwrap_or_default() {
                *left.get_mut(&payer).unwrap() -= part;
                if payer != *debtor {
                    out.push(Contribution { source: Source::Expense(i), debtor: debtor.clone(), creditor: payer, amount: part });
                }
            }
        }
    }
    for (i, (from, to, amount)) in payments.iter().enumerate() {
        out.push(Contribution { source: Source::Payment(i), debtor: to.clone(), creditor: from.clone(), amount: *amount });
    }
    out
}

/// Who owes whom directly (not simplified): [`contributions`] netted per pair.
/// Returns (debtor, creditor) -> amount > 0, one direction per pair. For every person,
/// what others owe them minus what they owe others equals their net balance.
pub fn pairwise(expenses: &[(Side, Side)], payments: &[(String, String, i64)]) -> BTreeMap<(String, String), i64> {
    let mut owe: BTreeMap<(String, String), i64> = BTreeMap::new();
    for c in contributions(expenses, payments) {
        *owe.entry((c.debtor, c.creditor)).or_insert(0) += c.amount;
    }
    let mut out = BTreeMap::new();
    for ((a, b), x) in &owe {
        if a < b {
            let y = owe.get(&(b.clone(), a.clone())).copied().unwrap_or(0);
            match x.cmp(&y) {
                std::cmp::Ordering::Greater => { out.insert((a.clone(), b.clone()), x - y); }
                std::cmp::Ordering::Less => { out.insert((b.clone(), a.clone()), y - x); }
                std::cmp::Ordering::Equal => {}
            }
        } else if !owe.contains_key(&(b.clone(), a.clone())) && *x != 0 {
            out.insert((a.clone(), b.clone()), *x);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_rupees_to_paise() {
        assert_eq!(parse_paise("1,234.5"), Some(123450));
        assert_eq!(parse_paise("₹ 99"), Some(9900));
        assert_eq!(parse_paise(".05"), Some(5));
        assert_eq!(parse_paise("10."), Some(1000));
        // a decimal comma, and grouping that only looks like one
        assert_eq!(parse_paise("12,50"), Some(1250));
        assert_eq!(parse_paise("12,5"), Some(1250));
        assert_eq!(parse_paise("1.234,50"), None, "mixed marks are refused, not guessed");
        assert_eq!(parse_paise("1,234"), Some(123400));
        assert_eq!(parse_paise("1,23,456"), Some(12345600));
        assert_eq!(parse_paise("1,234,56"), Some(123456));
        assert_eq!(parse_paise("1\u{a0}234"), Some(123400));
        for bad in ["", ".", "0", "1.234", "-5", "1e3", "abc", "10000000001"] {
            assert_eq!(parse_paise(bad), None, "{bad}");
        }
        assert_eq!(parse_paise("10000000000"), Some(MAX_AMOUNT));
    }

    #[test]
    fn formats_with_indian_grouping() {
        assert_eq!(format_paise(5), "0.05");
        assert_eq!(format_paise(123450), "1,234.50");
        assert_eq!(format_paise(12345678), "1,23,456.78");
        assert_eq!(format_paise(-1234567890), "-1,23,45,678.90");
    }

    #[test]
    fn splits_never_lose_a_paisa() {
        let names: Vec<String> = ["asha", "bala", "chirag"].iter().map(|s| s.to_string()).collect();
        let eq = split_weighted(1000, &names, &[1, 1, 1]).unwrap();
        assert_eq!(eq, vec![("asha".into(), 334), ("bala".into(), 333), ("chirag".into(), 333)]);
        let w = split_weighted(1001, &names, &[2, 1, 1]).unwrap();
        assert_eq!(w.iter().map(|s| s.1).sum::<i64>(), 1001);
        // 1 paisa over 3 people: only one share survives (zero shares are dropped).
        assert_eq!(split_weighted(1, &names, &[1, 1, 1]).unwrap(), vec![("asha".into(), 1)]);
    }

    #[test]
    fn pairwise_debts_add_up_to_each_net_balance() {
        let n = |s: &str| s.to_string();
        let expenses = vec![
            (vec![(n("asha"), 900)], vec![(n("asha"), 300), (n("bala"), 300), (n("chirag"), 300)]),
            (vec![(n("bala"), 100), (n("chirag"), 200)], vec![(n("asha"), 101), (n("bala"), 99), (n("chirag"), 100)]),
            (vec![(n("asha"), 7), (n("bala"), 5)], vec![(n("asha"), 5), (n("bala"), 4), (n("chirag"), 3)]),
        ];
        let payments = vec![(n("bala"), n("asha"), 250), (n("asha"), n("chirag"), 1000)];
        let pw = pairwise(&expenses, &payments);
        let mut net: BTreeMap<String, i64> = BTreeMap::new();
        for (paid, owed) in &expenses {
            for (p, v) in paid { *net.entry(p.clone()).or_default() += v; }
            for (p, v) in owed { *net.entry(p.clone()).or_default() -= v; }
        }
        for (f, t, a) in &payments {
            *net.entry(f.clone()).or_default() += a;
            *net.entry(t.clone()).or_default() -= a;
        }
        for (who, v) in &net {
            let owed_to: i64 = pw.iter().filter(|((_, c), _)| c == who).map(|(_, a)| a).sum();
            let owes: i64 = pw.iter().filter(|((d, _), _)| d == who).map(|(_, a)| a).sum();
            assert_eq!(owed_to - owes, *v, "{who}");
        }
        assert!(pw.values().all(|a| *a > 0));
        assert!(pw.keys().all(|(a, b)| !pw.contains_key(&(b.clone(), a.clone()))), "one direction per pair");
    }

    #[test]
    fn settlements_clear_every_balance() {
        let net: BTreeMap<String, i64> = [("a", 500), ("b", -300), ("c", -200), ("d", 0)].iter().map(|(k, v)| (k.to_string(), *v)).collect();
        let s = settle_suggestions(&net);
        let mut after = net.clone();
        for (f, t, x) in &s {
            *after.get_mut(f).unwrap() += x;
            *after.get_mut(t).unwrap() -= x;
        }
        assert!(after.values().all(|v| *v == 0));
        assert_eq!(s.len(), 2);
    }
}

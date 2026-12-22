# Changelog

Notable changes to Checksum, newest first. Versions follow [Semantic Versioning](https://semver.org).

## 0.1.4 (2026-12-22)

UPI apps refuse a payment to a person when another app starts it (a rule of NPCI's, who run UPI),
so the button that did that is gone. Instead:

- Pay copies the UPI ID and opens the UPI app you choose, and asks afterwards whether to record it.
- Save QR code puts the payment's QR code in your photos, amount included, to pick from the gallery
  in your UPI app's scanner.
- Show QR code sits next to what someone owes you, and the code is at the top of the screen.

Fixes:

- The UPI apps on your phone are found. The plugin always said there were none.
- A UPI payment the other person has already recorded today is asked about before it's added again.

## 0.1.3 (2026-12-22)

Added:

- Share your UPI ID with your groups, if you like: a switch in the UPI plugin, off to begin with.
  It's then filled in for whoever pays you. It travels with a sync, signed by your phone, and is
  never part of the group's history: change it or switch it off, and it's replaced or taken back.

Fixes:

- The payment screen no longer looks as if its bottom button sends money. Pay with UPI comes first,
  the button that only records says so, and without the UPI plugin the screen says how to add it.
- Settle up starts with how your balance adds up and a button for a payment you made. Writing down
  someone else's payment is now called that, "Record on their behalf", and sits with what
  they owe.
- Pay with UPI now works with UPI apps that couldn't read the UPI ID they were given (it arrived
  as "name%40bank"). The same goes for the QR code for being paid.
- The UPI app is no longer given the name your group uses for someone, so the name you check
  there is not one Checksum filled in. The payment's note is just "Checksum".

## 0.1.2 (2026-12-22)

Added:

- Every expense and payment shows whose phones have it: in the list and the chat, a small disc
  for each other person, filled in once their phone has the item as it is now. Open the item for
  the names. It works however the group syncs, and an edit starts it over.
- Receipts for cloud file sync: the Cloud file panel shows who is up to date with you, and
  whether your changes are in the file or still waiting. A group whose cloud file stops working
  says so at the top, with Try again.
- Recording a payment that was already recorded today, by you or by the other person, asks first.

Fixes:

- Scanning a QR code no longer turns the screen sideways.
- A group invite that was damaged or cut short is refused straight away, and says so. Joining
  names the group you're about to join.
- An edited or deleted expense's page says when it was added as well as when it was changed.
- Once everyone in a group is even, nobody is asked to pay. Debts that went round in a circle, as
  they can after settling with "simplify debts" on, were still listed on phones without it.
- Pausing someone on the People page now holds over Bluetooth too: their phone could still call in
  and sync.
- Tapping "1 item needs review" in a group opens that item.
- Settle up brings who owes whom into view; the Add expense button could cover it.
- "All settled" on the home card could be cut to "All" on narrow phones.
- Pulling down on the Sync screen, or tapping Sync now there, checks the cloud files too.
- The cloud file is checked every 5 seconds while the app is open (was 15), and read in full
  every 30 seconds (was 60).

## 0.1.1 (2026-12-21)

Fixes:

- Amounts in a group could take on another currency's sign after a back swipe that was let go.
- Joining under a name that somebody in the group already has no longer shows their balance as
  yours. The group says that the name is taken, and how to get in.
- A join request you dismiss stays dismissed. It used to come back at the next sync.
- Tapping the old name of someone who was handed over opens the person they became, instead of an
  empty page.
- Two phones no longer take turns rewriting the group's cloud file. That happened when one of them
  had a newer version of the app, or had removed a bill photo in a group with more photos than fit.
- Scanning a bill no longer flickers on a phone with its animations turned off.
- After a sync, "Up to date with 2 phones" counts only the phones that answered.
- Deleting a group you joined but haven't synced yet no longer says that nobody else has it.
- A UPI payment is recorded even if Android closes Checksum while your UPI app is open. It could go
  through and be left out.
- Someone removed from a group is no longer offered UPI for a payment they can't record. The payment
  screen says who can record it.
- An expense with its own date says "edited" after a change, not "added".

## 0.1.0 (2026-12-19)

First public release, in preparation.

- Releases are signed with Checksum's own key and built by a GitHub workflow; the README lists the
  certificate's fingerprint for checking an APK.
- Settings has Licences and credits: Checksum's licence, the fonts, emoji and libraries it
  includes, and every Rust crate in its core.
- Edit, delete and payment buttons appear only where the ledger's rules let you make that change.
- Documentation: a user guide, how it works, privacy, building and plugins, under `docs/`.

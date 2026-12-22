# User guide

This guide walks through Checksum from first launch to settling up. Checksum works without an
account or an internet connection: everything you add is kept on your phone and shared directly
with the phones of the people in your group.

- [Getting started](#getting-started)
- [Groups](#groups)
- [People](#people)
- [Adding an expense](#adding-an-expense)
- [Payments and settling up](#payments-and-settling-up)
- [Changing or deleting things](#changing-or-deleting-things)
- [Syncing](#syncing)
- [Inside a group](#inside-a-group)
- [Plugins](#plugins)
- [Settings](#settings)
- [Questions](#questions)

## Getting started

1. Install the APK from the [Releases](../../../releases) page (Android 8.0 or newer).
2. On first launch, a short story shows what the app does. You can then turn on any plugins you
   want, and type your name. This is the name your groups will see you by.
3. Choose how to start: **make a group**, **start a solo group** (for people who don't use the
   app), or **join a group** someone has invited you to.

## Groups

**Making a group.** Tap **New group** on home and give it a name. You are its creator. Only the
creator can add or remove members, which keeps the member list from being changed behind
anyone's back.

**Home** shows your overall balance across every group in your default currency (tap it for a
breakdown by person), what's next to settle, and your groups. Hold a group to peek at it. Swipe
a group right to pin it, or left to archive it. Archived groups sit at the bottom of the list;
swipe one right to bring it back, or left to delete it from your phone.

**Deleting a group** removes it only from your phone. The others keep it. If you are invited
back later, you return as yourself and your history syncs back to you.

**Currency.** Each group has a currency (group menu, then **Currency**). New groups use the
default set in Settings. Home totals only the groups in the default currency; the breakdown
lists the rest.

## People

**Inviting someone.** Open the group and tap **Invite** (or **People**, then **Invite
someone**). They can scan the QR code on your screen, or you can send the invite as a code over
any messenger.

**Joining.** Tap **Join** on home and scan the invite, or paste the code you were sent. Then pick
your name. The group's creator still has to let you in, in one of two ways:

- **In person**: the creator scans the code your phone shows.
- **Far away**: your phone sends a join request the next time it syncs with the creator's (or
  send the creator your code or an updates file). The creator approves it in the group, or
  dismisses it; someone dismissed by mistake can still be added in person.

A name can be used once in a group. If yours is taken, the group says so on your phone: delete it
there and join again with another name.

**People without the app.** In the People sheet, the creator can add people by name who don't
have the app. Anyone can add expenses and payments for them, and the creator looks after their
share. Later, either:

- they install the app and join under the same name: they become that person, with their own
  history; or
- the creator **hands them to a member** (for example, a child's share to a parent): their
  balance moves to that member.

A **solo group** is one where everyone but you is like this: a way to keep track of money with
people who never install the app.

**Removing someone.** The creator can remove a member from the People sheet. Their past expenses
and debts stay, and payments with them can still be recorded so old debts can be settled. They
can't add anything new.

**Anyone's ledger.** Tap any name, anywhere, to see whom that person owes, who owes them, and
the expenses behind every figure.

## Adding an expense

Tap **Add expense** at the bottom of a group. The price pad opens straight away.

- **The price pad** is a calculator: type `1240 + 380` and it adds up. Amounts are exact to the
  paisa.
- **What was it?** The name you give also picks the expense's icon (food, travel, rent and so
  on).
- **Paid by.** One person by default. Tap **Several people** to enter what each one put in.
- **Split**:
  - **Equally** among the people you select.
  - **Shares**: for example 2 shares for a couple and 1 for everyone else.
  - **Exact**: type each person's amount; a meter shows what's left to assign.
  - **Items**: add the bill's items one by one, each with its own price and people. The total is
    what the items add up to.
- **Tax and charges** (with Items): a rate or an amount, worked out on top of the item prices and
  shared in proportion to them, so everything adds up to the paisa.
- **Date.** If you're adding it later, set the day it happened. The time it was really added is
  always shown beside it.
- **Bill photo.** With the receipt scanner, the photo is kept with the expense and shared with
  the group (unless you turn that off in Settings).

Nothing you've typed is lost if Android closes the app while you're in the camera or on a call.

## Payments and settling up

**Settle up** in a group shows how your balance adds up, a button to record a payment you made, and
then who owes whom. By default it shows the direct debts between pairs
of people. In the group menu, **Advanced: simplify debts** shows instead the fewest payments that
settle the whole group (this changes only what's shown, not the ledger).

**Recording a payment.** **Record a payment you made** is for your own. When someone has paid
you, **Record on their behalf**, next to what they owe, writes it down for them. Add a note such
as "UPI" or "cash" if you like. A payment can be recorded by either of the two people in it (or,
for people without the app, by the group's creator).

**Paying through UPI.** UPI apps don't accept a payment to a person that another app started
(it's a rule for all of them), so you pay in your own UPI app and Checksum makes that quick. With
the UPI plugin on, tap **Pay** and either:

- **Copy the UPI ID and open** your UPI app: paste the ID there and type the amount, or
- **Save QR code**: it goes to your photos with the amount in it. In your UPI app, open the scanner
  and pick it from the gallery. (Some apps refuse larger amounts this way.)

Check the name your UPI app shows before you pay. Back in Checksum, tap **Yes, record it**. You type
the other person's UPI ID once, and your phone remembers it. **Already paid? Record**, at the bottom,
writes down a payment you made some other way.

**Being paid through UPI.** Tap **Show QR code** next to what someone owes you, and they scan it in
their UPI app, with the amount already in it. Once you have the money, tap **I've received it**.

**Sharing your UPI ID.** So that nobody has to type yours, add it in **Settings, Plugin store,
UPI payments** and switch on **Share it with my groups**. Everyone in your rupee groups gets it
the next time you sync, and it's filled in when they pay you. Change it there and they get the
new one; switch it off and it's taken back.

**Statements.** From anyone's ledger, **Share statement** makes a PDF of what they owe and are
owed in the group, with the expenses behind it.

## Changing or deleting things

Open any expense or payment to see it and its full history: every version, who made it, and
when.

- **Edit** or **Delete** appear only if you're allowed to make that change. For an expense, you
  must be one of the people in it; for a payment, one of its two people. The group's creator can
  also act for people without the app.
- **Deleting** never erases anything: the expense stays in the history, marked as deleted, and
  counts for nobody.
- **Disputes stick.** If you delete a charge against you, nobody else can later change that
  expense to charge you again. Only you can.
- **Conflicts.** If two people change the same expense in different ways before their phones
  meet, Checksum doesn't pick one. The expense is marked as a conflict and left out of the
  balances until someone in it opens it and taps **Keep this version** on the right one.
- **Possible duplicates.** Two identical payments recorded on different phones at about the same
  time are flagged. Both still count until one of the people in it deletes the extra one. If the
  payment is already on your phone when you go to record it, Checksum asks before adding another.

## Syncing

Phones in a group swap whatever the other is missing. Everything is encrypted with the group's
key, and every entry is checked by the phone that receives it.

**Nearby.** With both phones on the same Wi-Fi or one phone's hotspot, they find each other and
sync by themselves while the app is open: when they meet, after every change, and every 15
seconds. Pull down to sync now. The **Sync** screen on home shows nearby phones and lets you
start a sync by QR code when automatic discovery is blocked (some public Wi-Fi blocks it).

**Bluetooth.** With no network at all, phones sync over Bluetooth instead. No pairing is needed.

**Far away.** In the group menu, **Send updates (QR, text, file)**:

- **File**: share it over WhatsApp, email or anything else. The other person opens it with
  Checksum.
- **Text**: a code to paste, for messengers that don't take files.
- **Animated QR**: a code that loops on your screen; the other phone taps **Receive** on home and
  holds its camera to it until the bar fills.

An updates file holds everything you have for the group and can be opened more than once; it
works for joining too.

**Over the internet.** With the cloud plugin, one member creates a sync file in their Google
Drive, OneDrive or Dropbox (from the People sheet, **Cloud file**) and shares it with the group
from that app; the others open it in Checksum. From then on the group syncs through it, whatever
network everyone is on. The file is encrypted with the group's key, so the cloud provider can't
read it.

The Cloud file panel says whether your changes are in the file, and who is up to date with
you: each phone that reads the file leaves a receipt in it. If it says **Not yet** for long,
their phone hasn't opened the file, or your cloud app hasn't uploaded it. Many cloud apps upload
only on Wi-Fi unless you allow mobile data in their settings (in Google Drive: Settings, then
Data usage, then turn off "Transfer files only over Wi-Fi"). If the file stops working, the
group shows it at the top, with **Try again**. Pulling down on the Sync screen checks the cloud
files too.

**Who has what.** Beside each expense and payment there's a small disc for every other person in
the group: filled in once their phone has the item as it is now, an empty ring until then. (In a
group of six or more it's a count, like "3 of 7".) Open the item to see the names. It says that
the item is on their phone, not that they have looked at it.

**Who's up to date.** The People sheet shows, for each member, whether their phone and yours
agreed the last time you synced, and when that was.

## Inside a group

- **Activity**: everything that happened, as a timeline or as a chat. Search by item or name, and
  filter by type (expenses, payments, settlements), who paid, who received, and amount.
- **You**: your own ledger in the group: what you owe, what you're owed, and why.
- **Stats**: spending over time, a spending map, how money flows between people, and who paid
  against their share.
- **Notes**: a notes board pinned for everyone in the group, synced like expenses. Only a note's
  author can take it down.
- **People**: members, invites, people without the app, and the cloud file.

## Plugins

Plugins are optional extras. They're in **Settings, Plugin store**, and stay off until you turn
them on. Each one runs on your phone and sends nothing anywhere you haven't chosen.

- **Receipt scanner**: tap **Scan receipt** while adding an expense and photograph the bill, or
  pick a photo. The items, quantities, tax and total fill in for you to check. It reads the bill
  on your phone, offline, checks the bill's own arithmetic, and tells you if the items don't add
  up to the total. Nothing is saved until you tap Save.
- **UPI payments**: settle up through any UPI app on your phone (see above). UPI IDs stay on your
  phone unless you choose to share yours; your PIN and bank details never touch Checksum.
- **Cloud file sync**: sync a group over the internet through a file in your own cloud storage
  (see above).
- **Splitwise import**: in Splitwise, export a group as a spreadsheet. In Checksum, **Settings,
  Bring a group over**, and pick the file. You'll see the balances, checked against Splitwise's
  own, before anything is added. Every expense and payment keeps its day, each currency becomes
  its own group, and friends who join later pick up their own history.

## Settings

Tap the gear on home.

- **Appearance**: theme colour, accent, paper, light or dark, the balance card (metal or foil,
  any colour, with or without engraving), how group folders look, the card inside a group, and
  the font.
- **Chat bubbles** and **list rows**: three sizes each.
- **Vibration** and **Sounds**, each on or off.
- **Shiny cards**: the balance cards catch the light as you tilt the phone.
- **Bill photos**: share them with the group, or keep them on this phone only.
- **Plugin store**, **Bring a group over**, **Currency for new groups**.
- **Licences and credits**: Checksum's licence and the third-party work it includes.

## Questions

### Getting it working

**How do I install it?** On your phone, download the APK from the [Releases](../../../releases) page
and open it. Android asks whether your browser may install apps: allow it, then tap Install.
Android 8.0 or newer.

**Android warns that the app is from an unknown developer.** It says that for any app not installed
from the Play Store. Every release is built from the public source by GitHub Actions and signed
with the same key; the [README](../README.md#download) shows how to check it. Tap More details,
then Install anyway.

**How do I update?** Install the new APK over the old one. Everything is kept. Don't uninstall
first: uninstalling deletes the app's data from that phone.

### Using it

**Is there a backup?** Every phone in a group holds the whole group, so a group survives any one
phone. A group only you have (a solo group) lives only on your phone, so send yourself its
updates file now and then, or use a cloud file.

**What if I lose my phone?** Your groups are safe on your friends' phones. A key can't be moved to
a new phone yet, so on your new phone ask someone to invite you again and join under a new name,
such as "Asha (new phone)". Your old entries keep counting under your old name, and anyone you
owe, or who owes you, can still record payments with it. (Deleting a group and rejoining on the
*same* phone is different: the key is kept, so you come back as yourself.)

**Can someone cheat?** Nobody can change or forge another person's entries: each is signed by the
phone that made it, and every phone checks every entry against the same rules. See
[How it works](how-it-works.md).

**Does it need the internet?** No. Phones sync over Wi-Fi, a hotspot or Bluetooth with no
internet connection. The internet is used only if you choose the cloud plugin or send updates
through a messenger.

**What does Checksum collect?** Nothing. See [Privacy](privacy.md).

### When something's not right

**Phones can't find each other.** Open the app on both, and put them on the same Wi-Fi or one
phone's hotspot. Some public and office Wi-Fi stops devices seeing each other: on the Sync screen,
use Connect with a QR code, or turn on Bluetooth. Far apart, send an updates file.

**A friend's balance looks different from mine.** Your phones haven't synced since one of you
made a change. Sync, and both show the same figures. The People sheet shows who's in step with
you.

**I can't edit or delete something.** Only people in an expense can change it, and only the two
people in a payment can change that. The buttons appear only where you're allowed to.

**The receipt scanner read something wrong.** Check and fix the lines before saving; it warns when
the items don't add up to the bill's total. Flat, well-lit photos with the whole bill in frame
read best.

Still stuck? [Open an issue](../../../issues) on GitHub.

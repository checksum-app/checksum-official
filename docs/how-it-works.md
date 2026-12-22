# How it works

Checksum has no server. Each phone keeps the full ledger of every group it's in, and phones
exchange entries directly. This page explains how that stays correct and safe when phones are
offline for days, meet in any order, or belong to people who might try to cheat.

The protocol is defined by a reference simulator in Python, [`sim/ledger_sim.py`](../sim/ledger_sim.py).
Where this page and the simulator disagree, the simulator is right.

## The ledger

A group is an **append-only history of signed entries**. Nothing is ever edited in place or
deleted: a correction or a deletion is a new entry that points at what it replaces.

Every entry has:

| Field | Meaning |
|---|---|
| `group` | The group it belongs to. |
| `author` | The public key of the phone that made it (Ed25519). |
| `type` | What it is: `EXPENSE`, `PAY`, `CORRECT`, `VOID`, `ADD_MEMBER`, `NOTE` and so on. |
| `obj` | The thing it's about, for example one expense. All versions of an expense share it. |
| `data` | The content: who paid, who owes, amounts, note, items, date. |
| `seen` | The latest entries the author had seen when they made it. |
| `prev` | The latest versions of this object the author had seen. |
| `time` | When it was made. |

The entry's id is the SHA-256 hash of these fields in canonical CBOR (RFC 8949 deterministic
encoding), and the author signs it. Because each entry names the entries it had seen, the
history forms a graph rather than a single chain: two phones can add entries while apart, and
when they meet both histories simply merge.

**Money is integers.** Amounts are whole paise (or the currency's smallest unit), up to 10^12.
There is no floating point anywhere: not in Rust, not in the database, not in the app. A
person's balance is what they paid, minus what they owe, plus payments sent, minus payments
received; the balances in a group always add up to exactly zero.

**Every phone works out the same balances.** Balances are computed from the entries alone, so
any two phones holding the same entries show the same figures, whatever order the entries
arrived in.

## The rules

Every phone checks every entry it receives against the same rules, and refuses entries that
break them. A tampered entry fails its signature; a forged one fails the rules.

| Who may | Do what |
|---|---|
| The creator | Add and remove members, add people without the app, and hand them to a member. |
| A member | Add expenses and payments, and post notes. |
| Someone in an expense (paid or owes) | Correct it or delete it. |
| Either person in a payment | Correct its amount or delete it. The pair can't be changed. |
| A note's author | Take the note down. |
| The creator | Act for people without the app until they're handed over or join. |

A person may have several phones: each phone has its own key, and rules are checked by person.

The app never works these rules out for itself. Before it shows Edit, Delete or Save, it builds
the entry it would make and asks the ledger whether it would accept it. So the buttons on screen
always match the rules.

### Conflicts

If two people change the same expense differently while their phones are apart, the expense
ends up with two latest versions. Checksum doesn't pick a winner. The expense is **set aside**:
it counts for nobody until someone involved makes a new version (for example, "Keep this
version") that supersedes both.

### The objection lock

Once someone deletes an expense that charged them, nobody else may make a later version of it
that names them again. Only they can. Without this, whoever paid could re-add a disputed charge
straight after it was disputed, and the two could edit back and forth forever.

### Settled is settled

Who owes whom is worked out item by item, from the expenses and payments since everyone in the
group was last at zero. Without that, debts that go round in a circle (Asha owes Bala, Bala owes
Chitra, Chitra owes Asha, all the same amount) would be asked for though everyone is even.

### Duplicate payments

Two payments with the same people and amount, made on different phones without either having
seen the other, are flagged as a possible duplicate. Both still count: the app never drops money
silently. Either person can delete the extra one.

### People without the app

The creator can add a person who has no phone in the group (a "ghost"). Anyone can charge or pay
them, and the creator acts for them. Later the creator can **hand them over** to a real member,
whose balance then includes theirs, or the person can **join under the same name** and become
them, with their own history.

### Removing members

A removed member can't add anything more, and can't be named in new expenses. Their past
entries stay, and payments with them can still be recorded so old debts can be settled. Their
name stays reserved.

### Scoped keys for assistants

The protocol also supports a key with limited powers for an automated assistant: it can only
add expenses its owner paid or payments its owner is part of, up to a spending cap, and can
never correct, delete or add keys. This bounds what a fooled or misbehaving assistant could do.
The app's receipt scanner doesn't need it today, because it only fills in the form and you save.

## Syncing

A sync session is the same whatever carries it: Wi-Fi, Bluetooth, a file or a cloud file.

1. **Finding the group.** The first frame carries a random nonce and a tag derived from the group
   secret, so a phone in many groups can tell which group is meant without the group id being
   visible on the network.
2. **Encryption.** The phones run a Noise `NNpsk0` handshake, with the group secret (from the
   invite) as the pre-shared key. Everything after it is encrypted and authenticated. Knowing the
   group secret only proves someone was given an invite; every entry is still checked against
   the rules.
3. **Exchange.** Each side says which entries it has, and sends the other what it lacks, oldest
   first. Bill photos follow, if both sides have photo sharing on.
4. **Agreeing.** Each side ends with a fingerprint of its ledger. When both match and nothing has
   changed since, the app shows that member as in sync with you.

**Payment IDs** people choose to share travel with that last step, beside the ledger rather than in
it, because the ledger is for good and these can be changed or taken back. Each is signed by its
owner's device key together with the group and the time. A phone keeps the newest from each member
and passes it on, so nobody can put their own ID in someone else's place or bring back an old one.

**Nearby phones** find each other with a UDP broadcast beacon on the local network, with mDNS as
a fallback, or a QR code when the network blocks both. Sessions run over TCP.

**Bluetooth** (Android 10 and later) uses a Bluetooth Low Energy beacon to find nearby phones and
an LE L2CAP channel to talk. No pairing is involved. A phone seen on both Wi-Fi and Bluetooth is
treated as one, and Wi-Fi is tried first.

**Updates files** carry every entry of a group, compressed and sealed with ChaCha20-Poly1305
under a key derived from the group secret. They can be sent as a file, as text, or as an
animated QR code (the text split into frames that loop on screen). Opening one is idempotent,
and it can carry a join request, so someone can join a group entirely over a messenger.

**Cloud file sync** keeps one sealed updates file per group in a member's own cloud storage. Each
phone merges what's in the file with what it has and writes the result back. While the app is
open, it checks often whether the file changed; in the background, about every 15 minutes.

## Keys

Each group gets a fresh key on each phone, so a person's groups can't be linked by key. Keys are
stored in the app's private storage. If you delete a group, its key is kept, so if you're invited
back you return as yourself.

## How it's checked

- The **simulator** ([`sim/ledger_sim.py`](../sim/ledger_sim.py)) defines the protocol and runs
  scenarios and random runs.
- A **bounded model checker** ([`sim/explore.py`](../sim/explore.py)) tries every delivery order
  and attack on small groups.
- **Test vectors** ([`sim/vectors.json`](../sim/vectors.json)) pin the encoding and signatures:
  the Rust core must match them byte for byte.
- **Conformance traces** ([`sim/traces.json`](../sim/traces.json)) replay every entry the
  simulator receives in its scenarios, with the expected result and final balances, through the
  Rust core.
- **Fuzzing** in Rust generates random histories and checks that the rules hold, that balances
  add up to zero, and that the app's "would this be accepted?" answer always matches what the
  ledger does.
- **Multi-phone tests** run two and four phones through the real API with real sync sessions.

## Known limits

- **Forked or backdated keys.** The simulator can detect a phone that signs two conflicting
  histories or backdates entries (signed checkpoints and fork proofs). This isn't in the app yet,
  so the app makes no claim to catch it.
- **Key storage.** Keys are in app-private storage but not yet wrapped with an Android Keystore
  key.
- **A removed member's phone** can still make entries dated before their removal.

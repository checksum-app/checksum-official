# Security policy

Checksum keeps people's money records and syncs them between phones, so security reports are
taken seriously.

## Reporting a vulnerability

Please **don't open a public issue**. Report it privately through GitHub:
**Security** tab of this repository, then **Report a vulnerability**.

Include what you found, how to reproduce it, and what an attacker could do with it. You'll get a
reply within a week. Once a fix is released you'll be credited in the release notes, unless you'd
rather not be.

## Scope

In scope: the ledger protocol and its Rust implementation (forged or altered entries, balances
that can be manipulated, lost money), sync (eavesdropping, impersonating a phone or a member,
denial of service between phones), invites and QR codes, storage of keys on the phone, the
receipt scanner and plugins.

Out of scope: attacks that need an already unlocked, compromised phone, and problems in
third-party libraries that are already public (report those upstream, though a heads-up is
welcome).

## Supported versions

Only the latest release gets security fixes.

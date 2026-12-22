//! Checksum app layer over ledger-core: SQLite storage, transport-agnostic sync
//! sessions, QR codes and integer money helpers, exposed to Kotlin via UniFFI.
//! Protocol rules live in ledger-core only.

pub mod bring;
pub mod bundle;
pub mod codes;
pub mod ledger;
pub mod money;
pub mod payid;
pub mod photos;
pub mod store;
pub mod sync;

pub use ledger::{DacError, Ledger, Share};
pub use sync::SyncSession;

uniffi::setup_scaffolding!();

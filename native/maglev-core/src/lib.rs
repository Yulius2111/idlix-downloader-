//! Maglev Core, browser build: the ad blocker and torrent streaming.
pub mod error;
pub mod filters;
#[cfg(feature = "jni-bridge")]
mod stubs;
#[cfg(feature = "jni-bridge")]
mod torrent;

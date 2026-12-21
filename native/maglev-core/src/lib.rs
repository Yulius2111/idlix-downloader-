//! Maglev Core, browser build: only the ad blocker.
pub mod error;
pub mod filters;
#[cfg(feature = "jni-bridge")]
mod stubs;

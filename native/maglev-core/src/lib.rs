//! Maglev Core, browser build: the ad blocker.
pub mod error;
pub mod filters;
#[cfg(feature = "jni-bridge")]
mod stubs;

//! MyMusicServer mobile server library.
//!
//! This is the standalone Android server repository. It carries the same Rust
//! server modules as the MyMusicServer laptop server (`api`, `core`, `library`,
//! `model`, `net`, `pairing`, `settings`), without the Windows-only desktop
//! window, built-in Tailscale sidecar, or Windows binary.
//!
//! `mobile` is the Android lifecycle coordinator (the counterpart of the
//! Windows desktop backend) and `android_jni` is the thin JNI surface used by
//! `com.mymusic.server.NativeBridge`.

pub mod api;
pub mod core;
pub mod covers;
pub mod library;
pub mod metrics;
pub mod mobile;
pub mod model;
pub mod net;
pub mod pairing;
pub mod settings;

#[cfg(target_os = "android")]
mod android_jni;

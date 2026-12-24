//! JNI entry points used by the Android app (`com.mymusic.server.NativeBridge`).
//!
//! Only compiled for Android (`cfg(target_os = "android")`). The real server
//! logic stays in the cross-platform `mobile` module and the existing library
//! modules; these functions only translate Java/Kotlin strings and calls.

use crate::mobile::MobileServer;
use crate::net::{is_private_lan_ipv4, is_tailscale_ipv4, NetworkInfo};
use crate::settings::settings_path_in;
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use std::net::Ipv4Addr;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::ptr;
use std::sync::{Arc, Mutex, PoisonError};

static SERVER: Mutex<Option<Arc<MobileServer>>> = Mutex::new(None);

fn read_string(env: &mut JNIEnv, value: &JString) -> String {
    if value.as_raw().is_null() {
        return String::new();
    }
    match env.get_string(value) {
        Ok(text) => text.into(),
        Err(_) => String::new(),
    }
}

fn with_server(f: impl FnOnce(&Arc<MobileServer>)) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let server = SERVER.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some(server) = server.as_ref() {
            f(server);
        }
    }));
}

fn snapshot_json(fallback: &str) -> String {
    catch_unwind(AssertUnwindSafe(|| {
        let server = SERVER.lock().unwrap_or_else(PoisonError::into_inner);
        server
            .as_ref()
            .map(|server| server.snapshot_json())
            .unwrap_or_else(|| fallback.to_owned())
    }))
    .unwrap_or_else(|_| fallback.to_owned())
}

fn to_jstring(env: &mut JNIEnv, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(value) => value.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

/// `nativeInit(settingsDir)` - load settings/pairing from the app's private
/// files directory and start the background actor. Idempotent.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    settings_dir: JString,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let dir = read_string(&mut env, &settings_dir);
        if dir.trim().is_empty() {
            return;
        }
        let mut slot = SERVER.lock().unwrap_or_else(PoisonError::into_inner);
        if slot.is_none() {
            let path = settings_path_in(Path::new(&dir));
            *slot = Some(MobileServer::new(path));
        }
    }));
}

/// `nativeSnapshot(): String` - JSON snapshot for the UI and notification.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeSnapshot(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let json = snapshot_json("{}");
    catch_unwind(AssertUnwindSafe(|| to_jstring(&mut env, &json))).unwrap_or(ptr::null_mut())
}

/// `nativeSetFolder(path)` - choose the music folder (stored in settings.json).
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeSetFolder(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let path = read_string(&mut env, &path);
        if path.trim().is_empty() {
            return;
        }
        with_server(|server| server.set_folder(path.into()));
    }));
}

/// `nativeSetPort(port)` - change the listening port while stopped.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeSetPort(
    _env: JNIEnv,
    _class: JClass,
    port: i32,
) {
    let port = u16::try_from(port).unwrap_or(0);
    with_server(|server| server.set_port(port));
}

/// `nativeSetNetwork(lanIp, tailscaleIp)` - addresses found by Android's
/// connectivity monitor; pass empty strings when an address is absent.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeSetNetwork(
    mut env: JNIEnv,
    _class: JClass,
    lan_ip: JString,
    tailscale_ip: JString,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let lan_text = read_string(&mut env, &lan_ip);
        let tailscale_text = read_string(&mut env, &tailscale_ip);
        let lan_ip = lan_text
            .trim()
            .parse::<Ipv4Addr>()
            .ok()
            .filter(|ip| is_private_lan_ipv4(*ip));
        let tailscale_ip = tailscale_text
            .trim()
            .parse::<Ipv4Addr>()
            .ok()
            .filter(|ip| is_tailscale_ipv4(*ip));
        let network = NetworkInfo {
            lan_ip,
            tailscale_ip,
        };
        with_server(|server| server.set_network(network));
    }));
}

/// `nativeStart()` - scan the chosen folder and start serving.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeStart(
    _env: JNIEnv,
    _class: JClass,
) {
    with_server(|server| server.start());
}

/// `nativeStop()` - stop listening, cancel active streams and scans.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeStop(
    _env: JNIEnv,
    _class: JClass,
) {
    with_server(|server| server.stop());
}

/// `nativeRescan()` - rescan the music folder while running.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeRescan(
    _env: JNIEnv,
    _class: JClass,
) {
    with_server(|server| server.rescan());
}

/// `nativeRemovePhone()` - revoke every paired phone's key and rotate the code.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeRemovePhone(
    _env: JNIEnv,
    _class: JClass,
) {
    with_server(|server| server.remove_phone());
}

/// `nativeRemoveDevice(id)` - revoke one paired phone by its snapshot id.
#[no_mangle]
pub extern "system" fn Java_com_mymusic_server_NativeBridge_nativeRemoveDevice(
    _env: JNIEnv,
    _class: JClass,
    id: jlong,
) {
    let Ok(id) = u64::try_from(id) else {
        return;
    };
    with_server(|server| server.remove_device(id));
}

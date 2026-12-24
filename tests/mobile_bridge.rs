//! Integration tests for the Android/mobile bridge (`mobile` module).
//!
//! They drive the same `MobileServer` the JNI layer wraps, over a real
//! loopback listener, and exercise the unchanged MyMusicServer API: pairing,
//! `?key=` media links, cover thumbnails, Range streaming, rescan and phone
//! removal.

mod common;

use common::{build_sample_library, copy_fixture, fixtures_dir};
use mymusic_server::mobile::{MobileServer, MobileSnapshot};
use mymusic_server::net::NetworkInfo;
use mymusic_server::settings::settings_path_in;
use reqwest::header::{self, HeaderValue};
use reqwest::StatusCode;
use serde_json::{json, Value};
use std::net::{Ipv4Addr, TcpListener};
use std::path::Path;
use std::time::{Duration, Instant};
use tempfile::TempDir;

fn free_port() -> u16 {
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    listener.local_addr().unwrap().port()
}

fn loopback_network() -> NetworkInfo {
    NetworkInfo {
        lan_ip: Some(Ipv4Addr::LOCALHOST),
        tailscale_ip: None,
    }
}

async fn wait_for(
    server: &MobileServer,
    what: &str,
    mut predicate: impl FnMut(&MobileSnapshot) -> bool,
) -> MobileSnapshot {
    let deadline = Instant::now() + Duration::from_secs(20);
    loop {
        let snapshot = server.snapshot();
        if predicate(&snapshot) {
            return snapshot;
        }
        if Instant::now() >= deadline {
            panic!("timed out waiting for {what}; last snapshot: {snapshot:#?}");
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

async fn start_loopback(server: &MobileServer, library: &Path, port: u16, network: NetworkInfo) {
    server.set_folder(library.to_path_buf());
    server.set_port(port);
    server.set_network(network);
    server.start();
    wait_for(server, "server to start serving", |snapshot| {
        snapshot.phase == "running"
            && !snapshot.scanning
            && snapshot.status != "scanning"
            && snapshot.bound_addrs.iter().any(|addr| addr == "127.0.0.1")
    })
    .await;
}

#[tokio::test]
async fn mobile_server_serves_api_pairing_media_rescan_and_remove_phone() {
    let (library_temp, library) = build_sample_library();
    let data_dir = tempfile::tempdir().unwrap();
    let server = MobileServer::new(settings_path_in(data_dir.path()));
    let port = free_port();
    start_loopback(&server, &library, port, loopback_network()).await;

    let snapshot = server.snapshot();
    assert_eq!(snapshot.status, "waiting_for_phone");
    assert_eq!(snapshot.song_count, 7);
    assert_eq!(snapshot.skipped_count, 1);
    assert!(snapshot.library_version >= 1);
    assert_eq!(snapshot.host.as_deref(), Some("127.0.0.1"));
    assert_eq!(
        snapshot.url.as_deref(),
        Some(format!("http://127.0.0.1:{port}").as_str())
    );
    assert_eq!(
        snapshot.pairing_uri.as_deref(),
        Some(
            format!(
                "hometunes://pair?host=127.0.0.1&port={port}&code={}",
                snapshot.pairing_code
            )
            .as_str()
        )
    );
    assert!(snapshot.qr_width > 0);
    assert_eq!(
        snapshot.qr_modules.len(),
        snapshot.qr_width * snapshot.qr_width
    );

    let client = reqwest::Client::new();
    let base = format!("http://127.0.0.1:{port}");

    let status: Value = client
        .get(format!("{base}/api/v1/status"))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(status["name"], "MyMusicServer");
    assert_eq!(status["paired"], false);

    // Wrong code is refused and does not pair.
    let response = client
        .post(format!("{base}/api/v1/pair"))
        .json(&json!({
            "code": if snapshot.pairing_code == "000000" { "000001" } else { "000000" },
            "device_name": "Pixel 9"
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(
        response.json::<Value>().await.unwrap()["error"],
        "invalid_code"
    );

    // Correct code pairs once and returns the key.
    let response = client
        .post(format!("{base}/api/v1/pair"))
        .json(&json!({ "code": snapshot.pairing_code, "device_name": "Pixel 9" }))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let key = response.json::<Value>().await.unwrap()["key"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(key.len(), 64);

    let paired = wait_for(&server, "paired snapshot", |snapshot| {
        snapshot.paired && snapshot.paired_devices.len() == 1
    })
    .await;
    assert_eq!(paired.status, "paired");
    assert_eq!(paired.paired_device.as_deref(), Some("Pixel 9"));
    assert_eq!(paired.paired_devices[0].device_name, "Pixel 9");
    let first_id = paired.paired_devices[0].id;
    assert!(first_id > 0);

    // Pairing rotates the code, and a second phone can use the fresh code.
    let second_code = paired.pairing_code;
    let response = client
        .post(format!("{base}/api/v1/pair"))
        .json(&json!({ "code": second_code, "device_name": "Another Phone" }))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let second_key = response.json::<Value>().await.unwrap()["key"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(second_key.len(), 64);
    assert_ne!(second_key, key);

    let both = wait_for(&server, "second phone in snapshot", |snapshot| {
        snapshot.paired_devices.len() == 2
    })
    .await;
    assert_eq!(
        both
            .paired_devices
            .iter()
            .map(|device| device.device_name.as_str())
            .collect::<Vec<_>>(),
        vec!["Pixel 9", "Another Phone"]
    );
    assert_ne!(both.paired_devices[0].id, both.paired_devices[1].id);

    // Both slots full: a third phone gets 409 already_paired, even with the
    // current code.
    assert_ne!(both.pairing_code, second_code);
    let response = client
        .post(format!("{base}/api/v1/pair"))
        .json(&json!({ "code": both.pairing_code, "device_name": "Third Phone" }))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::CONFLICT);
    assert_eq!(
        response.json::<Value>().await.unwrap()["error"],
        "already_paired"
    );
    let response = client
        .get(format!("{base}/api/v1/songs"))
        .bearer_auth(&second_key)
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);

    // Library listing needs the key.
    let response = client
        .get(format!("{base}/api/v1/songs"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);

    let page: Value = client
        .get(format!("{base}/api/v1/songs"))
        .bearer_auth(&key)
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(page["total"], 7);
    let songs = page["songs"].as_array().unwrap();
    assert_eq!(songs.len(), 7);
    let midnight = songs
        .iter()
        .find(|song| song["title"] == "Midnight City")
        .expect("fixture song in library");
    let midnight_id = midnight["id"].as_str().unwrap();
    let midnight_size = midnight["size"].as_u64().unwrap();
    assert_eq!(midnight["mime"], "audio/mpeg");
    assert_eq!(midnight["has_cover"], true);

    // Media links authenticate with ?key= (for <audio>/<img>).
    let stream_path = format!("{base}/api/v1/songs/{midnight_id}/stream");
    let response = client
        .get(format!("{stream_path}?key={key}"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.headers()[header::CONTENT_TYPE], "audio/mpeg");
    assert_eq!(response.headers()[header::ACCEPT_RANGES], "bytes");
    assert_eq!(response.headers()[header::ACCESS_CONTROL_ALLOW_ORIGIN], "*");
    let full = response.bytes().await.unwrap();
    assert_eq!(full.len() as u64, midnight_size);

    // Byte ranges return 206 with Content-Range.
    let response = client
        .get(format!("{stream_path}?key={key}"))
        .header(header::RANGE, "bytes=0-99")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        response.headers()[header::CONTENT_RANGE],
        HeaderValue::from_str(&format!("bytes 0-99/{midnight_size}")).unwrap()
    );
    let range = response.bytes().await.unwrap();
    assert_eq!(range.len(), 100);
    assert_eq!(&range[..], &full[..100]);

    // CORS preflight works for direct media playback.
    let response = client
        .request(reqwest::Method::OPTIONS, &stream_path)
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::NO_CONTENT);
    assert_eq!(response.headers()[header::ACCESS_CONTROL_ALLOW_ORIGIN], "*");

    // Cover art and thumbnail sizing use the same query key.
    let cover_path = format!("{base}/api/v1/songs/{midnight_id}/cover");
    let response = client
        .get(format!("{cover_path}?key={key}"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let cover_type = response.headers()[header::CONTENT_TYPE]
        .to_str()
        .unwrap()
        .to_owned();
    assert!(cover_type == "image/png" || cover_type == "image/jpeg");
    assert!(!response.bytes().await.unwrap().is_empty());

    let response = client
        .get(format!("{cover_path}?key={key}&size=64"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert!(!response.bytes().await.unwrap().is_empty());

    // A missing key is refused on media routes.
    let response = client.get(&stream_path).send().await.unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);

    // Rescan picks up a newly added song while the server is running.
    let fixtures = fixtures_dir();
    copy_fixture(
        &fixtures,
        &library,
        "01_midnight.mp3",
        "Extra/New Track.mp3",
    );
    server.rescan();
    let rescanned = wait_for(&server, "rescan to pick up the new song", |snapshot| {
        snapshot.song_count == 8 && !snapshot.scanning
    })
    .await;
    assert!(rescanned.library_version > paired.library_version);
    assert!(rescanned.error.is_none());

    // Remove one phone by id: its key is revoked immediately while the other
    // phone stays paired, keeps its key and can keep streaming.
    let code_before_remove = both.pairing_code;
    server.remove_device(first_id);
    let one_left = wait_for(&server, "first phone removal", |snapshot| {
        snapshot.paired && snapshot.paired_devices.len() == 1
    })
    .await;
    assert_eq!(one_left.phase, "running");
    assert_eq!(one_left.status, "paired");
    assert_eq!(one_left.paired_device.as_deref(), Some("Another Phone"));
    assert_eq!(one_left.paired_devices[0].device_name, "Another Phone");
    assert_ne!(one_left.pairing_code, code_before_remove);
    assert!(one_left.pairing_code.len() == 6);
    let response = client
        .get(format!("{base}/api/v1/songs"))
        .bearer_auth(&key)
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    let response = client
        .get(format!("{stream_path}?key={key}"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    let response = client
        .get(format!("{base}/api/v1/songs"))
        .bearer_auth(&second_key)
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let response = client
        .get(format!("{stream_path}?key={second_key}"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.bytes().await.unwrap().len() as u64, midnight_size);

    // Remove Phone (legacy "remove all") revokes the remaining key too and
    // generates a fresh code.
    server.remove_phone();
    let removed = wait_for(&server, "phone removal", |snapshot| !snapshot.paired).await;
    assert_eq!(removed.phase, "running");
    assert_eq!(removed.status, "waiting_for_phone");
    assert!(removed.paired_devices.is_empty());
    assert_eq!(removed.pairing_code.len(), 6);
    assert!(removed
        .pairing_code
        .bytes()
        .all(|byte| byte.is_ascii_digit()));
    assert_ne!(removed.pairing_code, one_left.pairing_code);
    for removed_key in [&key, &second_key] {
        let response = client
            .get(format!("{base}/api/v1/songs"))
            .bearer_auth(removed_key)
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
        let response = client
            .get(format!("{stream_path}?key={removed_key}"))
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    }

    // Stop closes the listeners.
    server.stop();
    let stopped = wait_for(&server, "server to stop", |snapshot| {
        snapshot.phase == "stopped"
    })
    .await;
    assert_eq!(stopped.status, "stopped");
    assert!(stopped.bound_addrs.is_empty());
    assert!(client
        .get(format!("{base}/api/v1/status"))
        .send()
        .await
        .is_err());

    drop(server);
    drop(data_dir);
    drop(library_temp);
}

#[tokio::test]
async fn mobile_server_follows_network_changes_and_prefers_tailscale_address() {
    let (_library_temp, library) = build_sample_library();
    let data_dir = tempfile::tempdir().unwrap();
    let server = MobileServer::new(settings_path_in(data_dir.path()));
    let port = free_port();
    start_loopback(&server, &library, port, loopback_network()).await;

    let client = reqwest::Client::new();

    // Network disappears (for example switching from Wi-Fi to mobile data
    // without Tailscale): keep the library and running state, drop listeners.
    server.set_network(NetworkInfo::default());
    let offline = wait_for(&server, "listeners to drop with no network", |snapshot| {
        snapshot.bound_addrs.is_empty()
    })
    .await;
    assert_eq!(offline.phase, "running");
    assert_eq!(offline.status, "waiting_for_phone");
    assert_eq!(offline.host, None);
    assert_eq!(offline.url, None);
    assert_eq!(offline.pairing_uri, None);
    assert_eq!(offline.song_count, 7);
    assert!(client
        .get(format!("http://127.0.0.1:{port}/api/v1/status"))
        .send()
        .await
        .is_err());

    // Network returns: the same server listens again without a restart/scan.
    server.set_network(loopback_network());
    let online = wait_for(
        &server,
        "listeners to return with the network",
        |snapshot| snapshot.bound_addrs.iter().any(|addr| addr == "127.0.0.1"),
    )
    .await;
    assert_eq!(online.phase, "running");
    assert_eq!(online.error, None);
    let response = client
        .get(format!("http://127.0.0.1:{port}/api/v1/status"))
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);

    // When a Tailscale 100.x address is present it is advertised, while the
    // Wi-Fi address stays bound.
    server.set_network(NetworkInfo {
        lan_ip: Some(Ipv4Addr::LOCALHOST),
        tailscale_ip: Some(Ipv4Addr::new(100, 64, 1, 2)),
    });
    let both = wait_for(&server, "tailscale address to be advertised", |snapshot| {
        snapshot.host_kind == "tailscale"
    })
    .await;
    assert_eq!(both.host.as_deref(), Some("100.64.1.2"));
    assert!(both
        .pairing_uri
        .as_deref()
        .unwrap()
        .starts_with("hometunes://pair?host=100.64.1.2&port="));
    assert!(both.lan_ip.is_some());
    assert_eq!(both.tailscale_ip.as_deref(), Some("100.64.1.2"));

    drop(server);
}

#[tokio::test]
async fn mobile_server_restores_folder_port_and_pairing_from_settings() {
    let (_library_temp, library) = build_sample_library();
    let data_dir = tempfile::tempdir().unwrap();
    let settings = settings_path_in(data_dir.path());
    let port = free_port();

    // First run: choose folder/port and pair a phone.
    let key = {
        let server = MobileServer::new(&settings);
        start_loopback(&server, &library, port, loopback_network()).await;
        let code = server.snapshot().pairing_code;
        let client = reqwest::Client::new();
        let response = client
            .post(format!("http://127.0.0.1:{port}/api/v1/pair"))
            .json(&json!({ "code": code, "device_name": "Old Phone" }))
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        response.json::<Value>().await.unwrap()["key"]
            .as_str()
            .unwrap()
            .to_owned()
    }; // Dropping the first server stops its runtime.

    // Settings only store the key hash, never the raw key.
    let raw_settings = std::fs::read_to_string(&settings).unwrap();
    assert!(!raw_settings.contains(&key));
    assert!(raw_settings.contains("Old Phone"));

    // Second run (fresh process): folder, port and paired phone are restored.
    let server = MobileServer::new(&settings);
    let restored = server.snapshot();
    assert_eq!(
        restored.folder.as_deref(),
        Some(library.to_string_lossy().as_ref())
    );
    assert_eq!(restored.port, port);
    assert!(restored.paired);
    assert_eq!(restored.paired_device.as_deref(), Some("Old Phone"));

    server.set_network(loopback_network());
    server.start();
    wait_for(&server, "restored server to start serving", |snapshot| {
        snapshot.phase == "running" && !snapshot.scanning && snapshot.status == "paired"
    })
    .await;

    let response = reqwest::Client::new()
        .get(format!("http://127.0.0.1:{port}/api/v1/songs"))
        .bearer_auth(&key)
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let page: Value = response.json().await.unwrap();
    assert_eq!(page["total"], 7);

    drop(server);
}

#[allow(dead_code)]
fn _keep_temp_dir_type(_: TempDir) {}

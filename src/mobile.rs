//! Mobile (Android) server coordinator and snapshot shared with the Kotlin UI.
//!
//! This is the Android counterpart of `backend.rs`: it reuses `Core`, `api`,
//! `library`, `pairing`, `settings` and `net` unchanged, while leaving out the
//! Windows-only built-in Tailscale helper and egui window. Android supplies
//! the discovered Wi-Fi / Tailscale addresses through `set_network`, and the
//! listener set follows network changes while the server is running.

use crate::api;
use crate::core::Core;
use crate::library::ScanResult;
use crate::metrics::{ResourceUsage, UsageSampler};
use crate::net::{bind_error_message, pairing_uri, server_url, NetworkInfo};
use crate::pairing::PairedDevice;
use axum::serve;
use serde::{Deserialize, Serialize};
use std::net::{Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, PoisonError};
use tokio::net::TcpListener;
use tokio::runtime::Runtime;
use tokio::sync::mpsc;
use tokio::task::{JoinHandle, JoinSet};
use tokio_util::sync::CancellationToken;

/// Lifecycle phase of the mobile server.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MobilePhase {
    Stopped,
    Running,
    Error,
}

/// Snapshot handed to the Android UI as JSON. New fields are additive.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct MobileSnapshot {
    /// `stopped`, `running` or `error`.
    pub phase: String,
    /// `stopped`, `scanning`, `waiting_for_phone`, `paired`, `streaming` or `error`.
    pub status: String,
    pub running: bool,
    pub scanning: bool,
    pub error: Option<String>,
    pub folder: Option<String>,
    pub port: u16,
    /// Advertised host: Tailscale when present, otherwise Wi-Fi.
    pub host: Option<String>,
    /// `tailscale`, `wifi` or `none`.
    pub host_kind: String,
    pub url: Option<String>,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub bound_addrs: Vec<String>,
    pub pairing_code: String,
    /// `hometunes://pair?host=...&port=...&code=...` when an address exists.
    pub pairing_uri: Option<String>,
    /// QR module matrix (row-major, `1` = dark) and its width in modules.
    pub qr_width: usize,
    pub qr_modules: String,
    pub paired: bool,
    /// First paired phone's name, kept for older UI/notification callers.
    pub paired_device: Option<String>,
    /// Every paired phone (id + name, never keys); at most two.
    pub paired_devices: Vec<PairedDevice>,
    pub song_count: usize,
    pub skipped_count: usize,
    pub library_version: u64,
    pub lockout_seconds: u64,
    pub active_streams: usize,
    /// Server process CPU use as a percentage of total machine capacity (0-100).
    pub cpu_percent: f32,
    /// Resident memory of the server process in bytes.
    pub memory_bytes: u64,
    /// Total physical memory of the device in bytes (0 when unreadable).
    pub memory_total_bytes: u64,
    /// Resident memory of the server process as a percentage of total RAM (0-100).
    pub memory_percent: f32,
}

struct MobileView {
    phase: MobilePhase,
    scanning: bool,
    folder: Option<PathBuf>,
    port: u16,
    error: Option<String>,
    network: NetworkInfo,
    bound_addrs: Vec<Ipv4Addr>,
}

enum Command {
    SetFolder(PathBuf),
    SetPort(u16),
    SetNetwork(NetworkInfo),
    Start,
    Stop,
    Rescan,
    RemovePhone,
    RemoveDevice(u64),
    Shutdown,
}

enum Event {
    ScanDone {
        generation: u64,
        result: Result<ScanResult, String>,
    },
    RescanDone {
        generation: u64,
        result: Result<ScanResult, String>,
    },
    ServerEnded {
        id: u64,
        error: String,
    },
}

struct ServeHandle {
    id: u64,
    addrs: Vec<Ipv4Addr>,
    token: CancellationToken,
    task: JoinHandle<()>,
}

/// Handle to the mobile server actor. Cheap to hold for the app's lifetime.
pub struct MobileServer {
    core: Arc<Core>,
    view: Arc<Mutex<MobileView>>,
    commands: mpsc::UnboundedSender<Command>,
    runtime: Option<Runtime>,
    /// Samples process CPU/memory each time the UI asks for a snapshot.
    usage: Mutex<UsageSampler>,
}

impl MobileServer {
    /// Load settings/pairing from `settings_path` and start the actor.
    pub fn new(settings_path: impl Into<PathBuf>) -> Arc<Self> {
        let core = Core::load(settings_path);
        let settings = core.settings_snapshot();
        let view = Arc::new(Mutex::new(MobileView {
            phase: MobilePhase::Stopped,
            scanning: false,
            folder: settings.folder.clone(),
            port: settings.port,
            error: None,
            network: NetworkInfo::default(),
            bound_addrs: Vec::new(),
        }));

        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            // Tag reading, cover decoding and file checks use blocking threads;
            // a burst must not stall scans or requests.
            .max_blocking_threads(32)
            .thread_name("mymusic-mobile")
            .enable_all()
            .build()
            .expect("failed to start the MyMusicServer mobile runtime");

        let (command_tx, command_rx) = mpsc::unbounded_channel();
        let actor_core = core.clone();
        let actor_view = view.clone();
        runtime.spawn(async move {
            run_actor(command_rx, actor_core, actor_view).await;
        });

        Arc::new(Self {
            core,
            view,
            commands: command_tx,
            runtime: Some(runtime),
            usage: Mutex::new(UsageSampler::new()),
        })
    }

    pub fn core(&self) -> &Arc<Core> {
        &self.core
    }

    fn send(&self, command: Command) {
        let _ = self.commands.send(command);
    }

    pub fn set_folder(&self, folder: PathBuf) {
        self.send(Command::SetFolder(folder));
    }

    pub fn set_port(&self, port: u16) {
        self.send(Command::SetPort(port));
    }

    /// Supply the addresses discovered by Android's network monitor.
    pub fn set_network(&self, network: NetworkInfo) {
        self.send(Command::SetNetwork(network));
    }

    pub fn start(&self) {
        self.send(Command::Start);
    }

    pub fn stop(&self) {
        self.send(Command::Stop);
    }

    pub fn rescan(&self) {
        self.send(Command::Rescan);
    }

    pub fn remove_phone(&self) {
        self.send(Command::RemovePhone);
    }

    /// Remove one paired phone by id, leaving any other paired phone alone.
    pub fn remove_device(&self, id: u64) {
        self.send(Command::RemoveDevice(id));
    }

    /// A consistent snapshot of the server state for the UI and notification.
    pub fn snapshot(&self) -> MobileSnapshot {
        let view = self.view.lock().unwrap_or_else(PoisonError::into_inner);
        let (song_count, skipped_count, library_version) = self.core.library_counts();
        let port = view.port;
        let (code, paired_devices) = self.core.pairing_snapshot();
        let paired = !paired_devices.is_empty();
        let paired_device = paired_devices
            .first()
            .map(|device| device.device_name.clone());
        let host = view.network.tailscale_ip.or(view.network.lan_ip);
        let host_kind = if view.network.tailscale_ip.is_some() {
            "tailscale"
        } else if view.network.lan_ip.is_some() {
            "wifi"
        } else {
            "none"
        };
        let uri = host.map(|ip| pairing_uri(ip, port, &code));
        let (qr_width, qr_modules) = uri
            .as_deref()
            .and_then(qr_matrix)
            .unwrap_or((0, String::new()));

        let status = if view.phase == MobilePhase::Error {
            "error"
        } else if view.scanning {
            "scanning"
        } else if view.phase == MobilePhase::Stopped {
            "stopped"
        } else if self.core.active_streams() > 0 {
            "streaming"
        } else if paired {
            "paired"
        } else {
            "waiting_for_phone"
        };
        let phase = match view.phase {
            MobilePhase::Stopped => "stopped",
            MobilePhase::Running => "running",
            MobilePhase::Error => "error",
        };
        let lockout_seconds = self
            .core
            .lockout_remaining()
            .map(whole_seconds_remaining)
            .unwrap_or(0);
        let usage: ResourceUsage = self
            .usage
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .sample();

        MobileSnapshot {
            phase: phase.to_owned(),
            status: status.to_owned(),
            running: view.phase == MobilePhase::Running,
            scanning: view.scanning,
            error: view.error.clone(),
            folder: view
                .folder
                .as_ref()
                .map(|path| path.to_string_lossy().into_owned()),
            port,
            host: host.map(|ip| ip.to_string()),
            host_kind: host_kind.to_owned(),
            url: host.map(|ip| server_url(ip, port)),
            lan_ip: view.network.lan_ip.map(|ip| ip.to_string()),
            tailscale_ip: view.network.tailscale_ip.map(|ip| ip.to_string()),
            bound_addrs: view.bound_addrs.iter().map(Ipv4Addr::to_string).collect(),
            pairing_code: code,
            pairing_uri: uri,
            qr_width,
            qr_modules,
            paired,
            paired_device,
            paired_devices,
            song_count,
            skipped_count,
            library_version,
            lockout_seconds,
            active_streams: self.core.active_streams(),
            cpu_percent: usage.cpu_percent.clamp(0.0, 100.0),
            memory_bytes: usage.memory_bytes,
            memory_total_bytes: usage.memory_total_bytes,
            memory_percent: usage.memory_percent().clamp(0.0, 100.0),
        }
    }

    /// Snapshot encoded as JSON for the JNI bridge.
    pub fn snapshot_json(&self) -> String {
        serde_json::to_string(&self.snapshot()).unwrap_or_else(|_| "{}".to_owned())
    }
}

impl Drop for MobileServer {
    fn drop(&mut self) {
        let _ = self.commands.send(Command::Shutdown);
        if let Some(runtime) = self.runtime.take() {
            runtime.shutdown_background();
        }
    }
}

fn whole_seconds_remaining(remaining: std::time::Duration) -> u64 {
    let secs = remaining.as_secs();
    if remaining.subsec_nanos() > 0 {
        secs + 1
    } else {
        secs
    }
}

/// Row-major QR modules (`1` dark, `0` light) for the pairing URI.
fn qr_matrix(text: &str) -> Option<(usize, String)> {
    let code = qrcode::QrCode::new(text.as_bytes()).ok()?;
    let width = code.width();
    let modules: String = code
        .to_colors()
        .into_iter()
        .map(|color| {
            if color == qrcode::Color::Dark {
                '1'
            } else {
                '0'
            }
        })
        .collect();
    Some((width, modules))
}

struct Actor {
    core: Arc<Core>,
    view: Arc<Mutex<MobileView>>,
    events: mpsc::UnboundedSender<Event>,
    generation: u64,
    running: bool,
    serving: bool,
    scanning: bool,
    run_token: Option<CancellationToken>,
    serve: Option<ServeHandle>,
    next_serve_id: u64,
}

async fn run_actor(
    mut commands: mpsc::UnboundedReceiver<Command>,
    core: Arc<Core>,
    view: Arc<Mutex<MobileView>>,
) {
    let (events, mut event_rx) = mpsc::unbounded_channel();
    let mut actor = Actor {
        core,
        view,
        events,
        generation: 0,
        running: false,
        serving: false,
        scanning: false,
        run_token: None,
        serve: None,
        next_serve_id: 0,
    };

    loop {
        tokio::select! {
            biased;
            command = commands.recv() => {
                match command {
                    Some(Command::Shutdown) | None => {
                        actor.cancel_run();
                        break;
                    }
                    Some(command) => actor.handle_command(command).await,
                }
            }
            event = event_rx.recv() => {
                match event {
                    Some(event) => actor.handle_event(event).await,
                    None => break,
                }
            }
        }
    }
}

impl Actor {
    fn edit_view(&self, edit: impl FnOnce(&mut MobileView)) {
        let mut view = self.view.lock().unwrap_or_else(PoisonError::into_inner);
        edit(&mut view);
    }

    fn stop_serve(&mut self) {
        if let Some(handle) = self.serve.take() {
            handle.token.cancel();
            handle.task.abort();
        }
    }

    fn cancel_run(&mut self) {
        self.generation = self.generation.wrapping_add(1);
        if let Some(token) = self.run_token.take() {
            token.cancel();
        }
        self.stop_serve();
        self.running = false;
        self.serving = false;
        self.scanning = false;
    }

    fn enter_error(&mut self, message: String) {
        self.cancel_run();
        self.edit_view(|view| {
            view.phase = MobilePhase::Error;
            view.scanning = false;
            view.error = Some(message);
            view.bound_addrs.clear();
        });
    }

    /// Bind listeners on the current LAN/Tailscale addresses, or keep the
    /// existing ones when the address set has not changed.
    async fn reconcile_serve(&mut self) -> Result<(), String> {
        if !self.serving || !self.running {
            self.stop_serve();
            return Ok(());
        }
        let desired = {
            let view = self.view.lock().unwrap_or_else(PoisonError::into_inner);
            view.network.listen_addrs()
        };
        if desired.is_empty() {
            // No Wi-Fi or Tailscale address right now. Keep the library and
            // pairing state; listeners start as soon as the network returns.
            self.stop_serve();
            self.edit_view(|view| view.bound_addrs.clear());
            return Ok(());
        }
        if let Some(existing) = self.serve.as_ref() {
            if existing.addrs == desired {
                self.edit_view(|view| view.bound_addrs = desired);
                return Ok(());
            }
        }
        self.stop_serve();

        let port = self.core.port();
        let mut listeners = Vec::with_capacity(desired.len());
        for addr in &desired {
            match TcpListener::bind(SocketAddr::from((*addr, port))).await {
                Ok(listener) => listeners.push(listener),
                Err(error) => {
                    self.edit_view(|view| view.bound_addrs.clear());
                    return Err(bind_error_message(*addr, port, &error));
                }
            }
        }

        self.next_serve_id = self.next_serve_id.wrapping_add(1);
        let id = self.next_serve_id;
        let token = CancellationToken::new();
        let serve_token = token.clone();
        let events = self.events.clone();
        let core = self.core.clone();
        let task = tokio::spawn(async move {
            let result = serve_listeners(listeners, core, serve_token.clone()).await;
            if !serve_token.is_cancelled() {
                let error = result
                    .err()
                    .unwrap_or_else(|| "The server stopped unexpectedly.".to_owned());
                let _ = events.send(Event::ServerEnded { id, error });
            }
        });
        self.serve = Some(ServeHandle {
            id,
            addrs: desired.clone(),
            token,
            task,
        });
        self.edit_view(|view| view.bound_addrs = desired);
        Ok(())
    }

    async fn handle_command(&mut self, command: Command) {
        match command {
            Command::SetFolder(folder) => self.command_set_folder(folder),
            Command::SetPort(port) => self.command_set_port(port),
            Command::SetNetwork(network) => self.command_set_network(network).await,
            Command::Start => self.command_start(),
            Command::Stop => self.command_stop(),
            Command::Rescan => self.command_rescan(),
            Command::RemovePhone => match self.core.remove_phone() {
                Ok(()) => {}
                Err(message) => self.edit_view(|view| view.error = Some(message)),
            },
            Command::RemoveDevice(id) => match self.core.remove_device(id) {
                Ok(()) => {}
                Err(message) => self.edit_view(|view| view.error = Some(message)),
            },
            Command::Shutdown => self.cancel_run(),
        }
    }

    fn command_set_folder(&mut self, folder: PathBuf) {
        if self.running {
            return;
        }
        let changed = self.core.folder().as_deref() != Some(folder.as_path());
        match self.core.set_folder(Some(folder.clone())) {
            Ok(()) => {
                if changed {
                    self.core.reset_library();
                }
                self.edit_view(|view| {
                    view.folder = Some(folder);
                    view.phase = MobilePhase::Stopped;
                    view.scanning = false;
                    view.error = None;
                    view.bound_addrs.clear();
                });
            }
            Err(message) => self.edit_view(|view| view.error = Some(message)),
        }
    }

    fn command_set_port(&mut self, port: u16) {
        if self.running {
            return;
        }
        match self.core.set_port(port) {
            Ok(()) => self.edit_view(|view| {
                view.port = port;
                if view.phase == MobilePhase::Error {
                    view.phase = MobilePhase::Stopped;
                    view.error = None;
                }
            }),
            Err(message) => self.edit_view(|view| view.error = Some(message)),
        }
    }

    async fn command_set_network(&mut self, network: NetworkInfo) {
        self.edit_view(|view| view.network = network);
        if self.running && self.serving {
            match self.reconcile_serve().await {
                Ok(()) => self.edit_view(|view| {
                    if view.phase == MobilePhase::Running {
                        view.error = None;
                    }
                }),
                Err(message) => self.edit_view(|view| view.error = Some(message)),
            }
        }
    }

    fn command_start(&mut self) {
        if self.running {
            return;
        }
        let Some(folder) = self.core.folder() else {
            self.enter_error("Choose a music folder first.".to_owned());
            return;
        };
        if !folder.is_dir() {
            self.enter_error(format!(
                "Music folder not found: {}. Choose the folder again.",
                folder.display()
            ));
            return;
        }
        let port = self.core.port();
        if port == 0 {
            self.enter_error("Port must be between 1 and 65535.".to_owned());
            return;
        }

        if let Some(token) = self.run_token.take() {
            token.cancel();
        }
        self.stop_serve();
        self.generation = self.generation.wrapping_add(1);
        let generation = self.generation;
        let token = CancellationToken::new();
        self.run_token = Some(token.clone());
        self.running = true;
        self.serving = false;
        self.scanning = true;

        self.edit_view(|view| {
            view.phase = MobilePhase::Running;
            view.scanning = true;
            view.error = None;
            view.bound_addrs.clear();
        });

        let events = self.events.clone();
        let scan_root = folder;
        let core = self.core.clone();
        tokio::spawn(async move {
            let scan_task = tokio::task::spawn_blocking(move || core.scan(&scan_root));
            let result = tokio::select! {
                _ = token.cancelled() => return,
                joined = scan_task => match joined {
                    Ok(result) => result,
                    Err(error) => Err(format!("Scanning failed unexpectedly: {error}")),
                },
            };
            if token.is_cancelled() {
                return;
            }
            let _ = events.send(Event::ScanDone { generation, result });
        });
    }

    fn command_stop(&mut self) {
        self.cancel_run();
        self.edit_view(|view| {
            view.phase = MobilePhase::Stopped;
            view.scanning = false;
            view.error = None;
            view.bound_addrs.clear();
        });
    }

    fn command_rescan(&mut self) {
        if !self.running || self.scanning {
            return;
        }
        let Some(folder) = self.core.folder() else {
            self.edit_view(|view| view.error = Some("Choose a music folder first.".to_owned()));
            return;
        };
        if !folder.is_dir() {
            self.edit_view(|view| {
                view.error = Some(format!(
                    "Music folder not found: {}. Choose the folder again.",
                    folder.display()
                ));
            });
            return;
        }
        let Some(token) = self.run_token.clone() else {
            return;
        };
        let generation = self.generation;
        self.scanning = true;
        self.edit_view(|view| {
            view.scanning = true;
            view.error = None;
        });

        let events = self.events.clone();
        let core = self.core.clone();
        tokio::spawn(async move {
            let scan_task = tokio::task::spawn_blocking(move || core.scan(&folder));
            let result = tokio::select! {
                _ = token.cancelled() => return,
                joined = scan_task => match joined {
                    Ok(result) => result,
                    Err(error) => Err(format!("Scanning failed unexpectedly: {error}")),
                },
            };
            if token.is_cancelled() {
                return;
            }
            let _ = events.send(Event::RescanDone { generation, result });
        });
    }

    async fn handle_event(&mut self, event: Event) {
        match event {
            Event::ScanDone { generation, result } => {
                if generation != self.generation || !self.running {
                    return;
                }
                match result {
                    Ok(scan) => {
                        self.core.replace_library(scan);
                        self.scanning = false;
                        self.serving = true;
                        self.edit_view(|view| {
                            view.phase = MobilePhase::Running;
                            view.scanning = false;
                            view.error = None;
                        });
                        if let Err(message) = self.reconcile_serve().await {
                            self.enter_error(message);
                        }
                    }
                    Err(message) => self.enter_error(message),
                }
            }
            Event::RescanDone { generation, result } => {
                if generation != self.generation || !self.running || !self.scanning {
                    return;
                }
                self.scanning = false;
                match result {
                    Ok(scan) => {
                        self.core.replace_library(scan);
                        self.edit_view(|view| {
                            view.scanning = false;
                            view.error = None;
                        });
                    }
                    Err(message) => self.edit_view(|view| {
                        view.scanning = false;
                        view.error = Some(message);
                    }),
                }
            }
            Event::ServerEnded { id, error } => {
                if self.serve.as_ref().map(|handle| handle.id) == Some(id) {
                    self.enter_error(error);
                }
            }
        }
    }
}

/// Serve the shared API router on every bound listener until cancelled.
async fn serve_listeners(
    listeners: Vec<TcpListener>,
    core: Arc<Core>,
    token: CancellationToken,
) -> Result<(), String> {
    let mut tasks = JoinSet::new();
    for listener in listeners {
        let local = listener
            .local_addr()
            .map(|address| address.to_string())
            .unwrap_or_else(|_| "unknown address".to_owned());
        let app = api::router(core.clone());
        let shutdown = token.clone();
        tasks.spawn(async move {
            serve(
                listener,
                app.into_make_service_with_connect_info::<SocketAddr>(),
            )
            .with_graceful_shutdown(shutdown.cancelled_owned())
            .await
            .map_err(|error| format!("The server on {local} stopped: {error}"))
        });
    }

    if tasks.is_empty() {
        return Err("No listening addresses were available.".to_owned());
    }

    let outcome = tokio::select! {
        _ = token.cancelled() => Ok(()),
        joined = tasks.join_next() => {
            token.cancel();
            match joined {
                Some(Ok(Ok(()))) => Err("The server stopped unexpectedly.".to_owned()),
                Some(Ok(Err(error))) => Err(error),
                Some(Err(error)) => Err(format!("A server task failed: {error}")),
                None => Err("The server stopped unexpectedly.".to_owned()),
            }
        }
    };

    tasks.abort_all();
    while tasks.join_next().await.is_some() {}
    outcome
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings::settings_path_in;
    use std::time::Instant;

    fn wait_for(
        server: &MobileServer,
        mut predicate: impl FnMut(&MobileSnapshot) -> bool,
    ) -> MobileSnapshot {
        let deadline = Instant::now() + std::time::Duration::from_secs(5);
        loop {
            let snapshot = server.snapshot();
            if predicate(&snapshot) {
                return snapshot;
            }
            assert!(
                Instant::now() < deadline,
                "timed out waiting for snapshot; last was {snapshot:#?}"
            );
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
    }

    #[test]
    fn snapshot_reports_stopped_state_and_qr_for_advertised_tailscale_address() {
        let dir = tempfile::tempdir().unwrap();
        let server = MobileServer::new(settings_path_in(dir.path()));
        server.set_network(NetworkInfo {
            lan_ip: Some(Ipv4Addr::new(192, 168, 1, 20)),
            tailscale_ip: Some(Ipv4Addr::new(100, 101, 102, 103)),
        });
        let snapshot = wait_for(&server, |snapshot| {
            snapshot.host.as_deref() == Some("100.101.102.103")
        });
        assert_eq!(snapshot.phase, "stopped");
        assert_eq!(snapshot.status, "stopped");
        assert_eq!(snapshot.host.as_deref(), Some("100.101.102.103"));
        assert_eq!(snapshot.host_kind, "tailscale");
        assert_eq!(snapshot.url.as_deref(), Some("http://100.101.102.103:8080"));
        let uri = snapshot.pairing_uri.clone().unwrap();
        assert_eq!(
            uri,
            format!(
                "hometunes://pair?host=100.101.102.103&port=8080&code={}",
                snapshot.pairing_code
            )
        );
        assert!(snapshot.qr_width > 0);
        assert_eq!(
            snapshot.qr_modules.len(),
            snapshot.qr_width * snapshot.qr_width
        );
        assert!(snapshot
            .qr_modules
            .chars()
            .all(|module| module == '0' || module == '1'));
        assert!((0.0..=100.0).contains(&snapshot.cpu_percent));
        assert!((0.0..=100.0).contains(&snapshot.memory_percent));
        if snapshot.memory_total_bytes > 0 {
            assert!(snapshot.memory_bytes <= snapshot.memory_total_bytes);
        }
        let json = server.snapshot_json();
        assert!(json.contains("\"cpu_percent\""));
        assert!(json.contains("\"memory_bytes\""));
        assert!(json.contains("\"memory_total_bytes\""));
        assert!(json.contains("\"memory_percent\""));
    }

    #[test]
    fn snapshot_falls_back_to_wifi_and_has_no_uri_without_network() {
        let dir = tempfile::tempdir().unwrap();
        let server = MobileServer::new(settings_path_in(dir.path()));
        server.set_network(NetworkInfo {
            lan_ip: Some(Ipv4Addr::new(192, 168, 1, 20)),
            tailscale_ip: None,
        });
        let snapshot = wait_for(&server, |snapshot| {
            snapshot.host.as_deref() == Some("192.168.1.20")
        });
        assert_eq!(snapshot.host_kind, "wifi");
        assert!(snapshot.pairing_uri.is_some());

        server.set_network(NetworkInfo::default());
        let offline = wait_for(&server, |snapshot| snapshot.host.is_none());
        assert_eq!(offline.host_kind, "none");
        assert_eq!(offline.url, None);
        assert_eq!(offline.pairing_uri, None);
        assert_eq!(offline.qr_width, 0);
        assert!(offline.qr_modules.is_empty());
    }
}

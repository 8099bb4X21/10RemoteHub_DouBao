//! Cross-platform `nusb` collector for the `0416:0602` USB receiver and USB HID discovery.
//!
//! Shared across macOS, Windows (WinUSB), and Linux:
//! - Strictly decouples key interfaces (`MI_01`, `MI_04`) from voice interface (`MI_03`).
//! - Never reports a fake green light when `MI_04` fails to open.
//! - Runs `Usb0416VoiceSession` handshake, keepalive (`01 0a 54 45`), idle sync, and G.722.1 decode.

use crate::platform::DetectedDevice;
use nusb::transfer::{ControlIn, ControlType, Recipient, RequestBuffer};
use remotehub_core::diagnostics::CollectorStage;
use remotehub_core::hid_reports::HidReports;
use remotehub_core::model::RawKeyPacket;
use remotehub_core::protocols::{
    RECEIVER_0416_0601, RECEIVER_0416_0602, USB_0416_IDLE_SYNC_INTERVAL_MS,
    USB_0416_KEY_INTERFACES, USB_0416_MOUSE_INTERFACE, USB_0416_VOICE_INTERFACE, Usb0416Phase,
    Usb0416Variant, Usb0416VoicePipes, Usb0416VoiceSession, UsbPipeKind, is_usb_0416_receiver,
    usb_0416_voice_pipes,
};
use remotehub_core::source::{ChannelHealth, HealthCode, SourceEvent, SourceStatus, TransportKind};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const USB_0416_LOG_MAX_BYTES: u64 = 512 * 1024;
const VOICE_KEEPALIVE_IMPLICIT_TIMEOUT_MS: u64 = 150;
const VOICE_STOP_TIMEOUT_MS: u64 = 250;
const VOICE_DEFAULT_CMD_TIMEOUT_MS: u64 = 1_000;
const IDLE_SYNC_MAX_BACKOFF_MS: u64 = 300_000;

/// Privacy-safe diagnostic log for USB `0416:0602` (`<logs>/usb-0416.log`, capped at 512 KiB).
/// Records pipes, control frames (first 16 bytes max), command timings, and take counters — never
/// audio payloads or keystrokes.
#[derive(Clone, Default)]
struct Usb0416Log {
    path: Option<PathBuf>,
    lock: Arc<Mutex<()>>,
}

impl Usb0416Log {
    fn new(log_dir: Option<PathBuf>) -> Self {
        Self {
            path: log_dir.map(|d| d.join("usb-0416.log")),
            lock: Arc::new(Mutex::new(())),
        }
    }

    fn line(&self, msg: &str) {
        let Some(path) = self.path.as_ref() else {
            return;
        };
        let _guard = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(dir) = path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        if std::fs::metadata(path).is_ok_and(|m| m.len() >= USB_0416_LOG_MAX_BYTES) {
            let _ = std::fs::rename(path, path.with_extension("log.1"));
        }
        let ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs_f64())
            .unwrap_or(0.0);
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(path)
        {
            use std::io::Write;
            let _ = writeln!(f, "{ts:.3} {msg}");
        }
    }
}

fn hex_slice(bytes: &[u8], limit: usize) -> String {
    let mut out = String::with_capacity(bytes.len().min(limit) * 2);
    for &b in bytes.iter().take(limit) {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

fn is_audio_frame(pkt: &[u8]) -> bool {
    pkt.len() >= 2 && pkt[0] == 0x01 && pkt[1] == 0x81
}

fn audio_frame_seq(pkt: &[u8]) -> Option<u32> {
    (pkt.len() >= 50).then(|| u32::from_le_bytes([pkt[46], pkt[47], pkt[48], pkt[49]]))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct VoiceCmdPolicy {
    timeout: Duration,
    is_keepalive: bool,
    is_idle_sync: bool,
}

fn voice_command_policy(cmd: &[u8], phase: Usb0416Phase, implicit: bool) -> VoiceCmdPolicy {
    let p4 = if cmd.len() >= 4 {
        [cmd[0], cmd[1], cmd[2], cmd[3]]
    } else {
        [0; 4]
    };
    match p4 {
        [0x01, 0x01, 0x00, 0x00] | [0x01, 0x82, 0x01, 0x00] => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_STOP_TIMEOUT_MS),
            is_keepalive: false,
            is_idle_sync: false,
        },
        [0x01, 0x0A, 0x54, 0x45] => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_KEEPALIVE_IMPLICIT_TIMEOUT_MS),
            is_keepalive: true,
            is_idle_sync: false,
        },
        [0x01, 0x01, 0x01, 0x00] if implicit => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_KEEPALIVE_IMPLICIT_TIMEOUT_MS),
            is_keepalive: false,
            is_idle_sync: false,
        },
        [0x01, 0x07, 0x05, 0x00] => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_DEFAULT_CMD_TIMEOUT_MS),
            is_keepalive: phase == Usb0416Phase::Streaming,
            is_idle_sync: phase == Usb0416Phase::Idle,
        },
        [0x01, 0x08, 0x01, 0x00] if phase == Usb0416Phase::Idle => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_DEFAULT_CMD_TIMEOUT_MS),
            is_keepalive: false,
            is_idle_sync: true,
        },
        _ => VoiceCmdPolicy {
            timeout: Duration::from_millis(VOICE_DEFAULT_CMD_TIMEOUT_MS),
            is_keepalive: false,
            is_idle_sync: false,
        },
    }
}

fn idle_sync_backoff_ms(failures: u32) -> u64 {
    let shift = failures.min(5);
    USB_0416_IDLE_SYNC_INTERVAL_MS
        .saturating_mul(1u64 << shift)
        .min(IDLE_SYNC_MAX_BACKOFF_MS)
}

/// Read-only USB HID device scan (never opens or claims any live interface).
pub fn scan_usb_devices_readonly() -> Vec<DetectedDevice> {
    let Ok(iter) = nusb::list_devices() else {
        return Vec::new();
    };
    let mut found = Vec::new();
    for info in iter {
        let vid = info.vendor_id();
        let pid = info.product_id();
        let is_0416 = is_usb_0416_receiver(vid, pid);
        let has_hid = info.interfaces().any(|i| i.class() == 0x03);
        if !is_0416 && !has_hid {
            continue;
        }
        let name = if (vid, pid) == RECEIVER_0416_0602 {
            "专用 USB 接收器 (0416:0602)".to_string()
        } else if (vid, pid) == RECEIVER_0416_0601 {
            "专用 USB 接收器 (0416:0601)".to_string()
        } else {
            format!("USB 遥控器 ({vid:04X}:{pid:04X})")
        };
        found.push(DetectedDevice {
            id: format!("usb:{vid:04x}:{pid:04x}"),
            name,
            transport: "USB".to_string(),
            vendor: vid,
            product: pid,
            vendor_id_source: None,
            voice_protocol: is_0416.then(|| "usb-0416-0602".to_string()),
            exclusive_ready: is_0416,
            needs_takeover: cfg!(target_os = "windows") && is_0416,
            instance_id: None,
        });
    }
    found
}

/// Live background supervisor for a `0416:0602` USB receiver using pure-Rust `nusb`.
/// Lightweight cloneable command handle for `Usb0416Collector` that does NOT own the worker
/// `JoinHandle`, so callbacks can safely dispatch voice commands without any risk of self-join deadlock (R6-09).
#[derive(Clone)]
pub struct Usb0416VoiceHandle {
    voice_tx: Sender<bool>,
}

impl Usb0416VoiceHandle {
    pub fn set_voice_active(&self, active: bool) {
        let _ = self.voice_tx.send(active);
    }
}

/// While set, the collector releases the receiver and does not reopen it. Windows needs this
/// while the driver helper swaps the interface driver: an open WinUSB handle vetoes the device
/// restart, and the stock driver would only come back after a reboot.
static PAUSED: AtomicBool = AtomicBool::new(false);

/// Release (true) or allow reopening (false) the `0416:0602` receiver.
pub fn set_usb0416_paused(paused: bool) {
    PAUSED.store(paused, Ordering::SeqCst);
}

fn usb0416_paused() -> bool {
    PAUSED.load(Ordering::SeqCst)
}

pub struct Usb0416Collector {
    stop_flag: Arc<AtomicBool>,
    voice_tx: Sender<bool>,
    worker: Option<JoinHandle<()>>,
}

impl Usb0416Collector {
    pub fn spawn<F>(on_event: F) -> Self
    where
        F: Fn(SourceEvent) + Send + Sync + 'static,
    {
        Self::spawn_with_log_dir(None, on_event)
    }

    pub fn spawn_with_log_dir<F>(log_dir: Option<PathBuf>, on_event: F) -> Self
    where
        F: Fn(SourceEvent) + Send + Sync + 'static,
    {
        let stop_flag = Arc::new(AtomicBool::new(false));
        let stop_bg = Arc::clone(&stop_flag);
        let (voice_tx, voice_rx) = mpsc::channel::<bool>();
        let cb = Arc::new(on_event);
        let log = Usb0416Log::new(log_dir);

        let worker = thread::Builder::new()
            .name("remotehub-usb-0416".to_string())
            .spawn(move || run_supervisor(stop_bg, voice_rx, cb, log))
            .ok();

        Self {
            stop_flag,
            voice_tx,
            worker,
        }
    }

    pub fn voice_handle(&self) -> Usb0416VoiceHandle {
        Usb0416VoiceHandle {
            voice_tx: self.voice_tx.clone(),
        }
    }

    pub fn set_voice_active(&self, active: bool) {
        let _ = self.voice_tx.send(active);
    }

    pub fn stop(&mut self) {
        self.stop_flag.store(true, Ordering::SeqCst);
        if let Some(handle) = self.worker.take() {
            if handle.thread().id() == thread::current().id() {
                return;
            }
            handle.thread().unpark();
            // Every USB transfer in `run_supervisor` is cancellable via `stop_flag` + bounded
            // deadline (R6-17), so joining waits cleanly for interface release!
            let _ = handle.join();
        }
    }
}

impl Drop for Usb0416Collector {
    fn drop(&mut self) {
        self.stop();
    }
}

fn run_supervisor(
    stop: Arc<AtomicBool>,
    voice_rx: Receiver<bool>,
    on_event: Arc<dyn Fn(SourceEvent) + Send + Sync>,
    log: Usb0416Log,
) {
    let start_epoch = Instant::now();
    while !stop.load(Ordering::Relaxed) {
        if usb0416_paused() {
            sleep_interruptible(&stop, Duration::from_millis(300));
            continue;
        }
        let dev_info = nusb::list_devices().ok().and_then(|it| {
            let mut fallback_0601 = None;
            for d in it {
                let pair = (d.vendor_id(), d.product_id());
                if pair == RECEIVER_0416_0602 {
                    return Some(d);
                }
                if pair == RECEIVER_0416_0601 && fallback_0601.is_none() {
                    fallback_0601 = Some(d);
                }
            }
            fallback_0601
        });

        let Some(info) = dev_info else {
            on_event(SourceEvent::StatusChanged(SourceStatus {
                source_id: "usb:0416:0602".to_string(),
                transport: TransportKind::UsbDirect,
                keys: ChannelHealth::Unavailable {
                    code: HealthCode::WaitingForDevice,
                    hint: "等待 USB 接收器插入。".to_string(),
                },
                voice: ChannelHealth::NotApplicable,
                exclusive_keys: false,
            }));
            sleep_interruptible(&stop, Duration::from_millis(1200));
            continue;
        };

        let vid = info.vendor_id();
        let pid = info.product_id();
        let variant = Usb0416Variant::from_product(pid);
        let source_id = format!("usb:{vid:04x}:{pid:04x}");
        let serial = info.serial_number().map(str::to_string);
        let device = match info.open() {
            Ok(d) => {
                log.line(&format!("opened {vid:04x}:{pid:04x} serial={serial:?}"));
                d
            }
            Err(err) => {
                log.line(&format!(
                    "open {vid:04x}:{pid:04x} failed serial={serial:?} err={err}"
                ));
                on_event(SourceEvent::CollectorDiagnostic {
                    stage: CollectorStage::ClaimFailed,
                    interface: None,
                    errno: err.raw_os_error(),
                });
                on_event(SourceEvent::StatusChanged(SourceStatus {
                    source_id: source_id.clone(),
                    transport: TransportKind::UsbDirect,
                    keys: ChannelHealth::Unavailable {
                        code: HealthCode::DriverInterfaceInactive,
                        hint: "无法打开接收器接口，请重新插拔接收器或检查权限。".to_string(),
                    },
                    voice: ChannelHealth::Unavailable {
                        code: HealthCode::VoiceChannelUnavailable,
                        hint: "语音接口暂不可用。".to_string(),
                    },
                    exclusive_keys: false,
                }));
                sleep_interruptible(&stop, Duration::from_millis(2000));
                continue;
            }
        };

        // 1. Independently claim key interfaces (`MI_01`, `MI_04`); on Windows, receivers taken
        // over by 1.1.3+ expose both `MI_01` (Consumer Control: Home/Back/OK/Volume/Mute) and
        // `MI_04` (Keyboard) on WinUSB; earlier takeovers expose `MI_04` only until re-taken over.
        let keys_stop = Arc::new(AtomicBool::new(false));
        let mut key_threads = Vec::new();
        let mut mi04_claimed = false;
        let mut mi01_claimed = false;

        for iface_num in USB_0416_KEY_INTERFACES {
            let iface = match claim_usb_interface(&device, iface_num) {
                Ok(i) => i,
                Err(err) => {
                    log.line(&format!("key_iface={iface_num} claim_failed err={err}"));
                    on_event(SourceEvent::CollectorDiagnostic {
                        stage: CollectorStage::KeyClaimFailed,
                        interface: Some(iface_num),
                        errno: err.raw_os_error(),
                    });
                    continue;
                }
            };
            // Parse exact HID report descriptor length from the 0x21 HID descriptor so 0416:0602 never stalls on oversized GET_DESCRIPTOR.
            // Use cancellable bounded wait so `stop()` promptly cancels init transfers and releases interfaces (R6-17)!
            let desc_len = hid_report_descriptor_length(&iface).unwrap_or(256);
            let Some(desc_res) = block_on_cancellable_pair(
                iface.control_in(ControlIn {
                    control_type: ControlType::Standard,
                    recipient: Recipient::Interface,
                    request: 0x06,
                    value: 0x2200,
                    index: u16::from(iface_num),
                    length: desc_len,
                }),
                &stop,
                &keys_stop,
                Some(Instant::now() + Duration::from_millis(1500)),
            ) else {
                if stop.load(Ordering::Acquire) {
                    break;
                }
                log.line(&format!("key_iface={iface_num} desc_timeout len={desc_len}"));
                continue;
            };
            let desc = match desc_res.into_result() {
                Ok(d) => d,
                Err(err) => {
                    log.line(&format!("key_iface={iface_num} desc_err={err} len={desc_len}"));
                    continue;
                }
            };
            let mut parser = match HidReports::parse(&desc) {
                Ok(p) => p,
                Err(err) => {
                    log.line(&format!(
                        "key_iface={iface_num} parse_err={err} raw_len={}",
                        desc.len()
                    ));
                    continue;
                }
            };
            let Some((ep_addr, ep_is_bulk, ep_pkt_size)) = iface.descriptors().find_map(|alt| {
                alt.endpoints()
                    .find(|e| e.direction() == nusb::transfer::Direction::In)
                    .map(|e| {
                        (
                            e.address(),
                            e.transfer_type() == nusb::transfer::EndpointType::Bulk,
                            e.max_packet_size().clamp(8, 64),
                        )
                    })
            }) else {
                log.line(&format!("key_iface={iface_num} no_in_endpoint"));
                continue;
            };

            log.line(&format!(
                "key_iface={iface_num} ready ep=0x{ep_addr:02X}({},{}B) desc_len={}",
                if ep_is_bulk { "bulk" } else { "intr" },
                ep_pkt_size,
                desc.len()
            ));

            if iface_num == 4 {
                mi04_claimed = true;
            } else {
                mi01_claimed = true;
            }
            let k_stop = Arc::clone(&keys_stop);
            let g_stop = Arc::clone(&stop);
            let cb = Arc::clone(&on_event);
            if let Ok(h) = thread::Builder::new()
                .name(format!("remotehub-usb-keys-{iface_num}"))
                .spawn(move || {
                    while !k_stop.load(Ordering::Acquire) && !g_stop.load(Ordering::Acquire) {
                        let comp_opt = if ep_is_bulk {
                            block_on_cancellable_pair(
                                iface.bulk_in(ep_addr, RequestBuffer::new(ep_pkt_size)),
                                &k_stop,
                                &g_stop,
                                None,
                            )
                        } else {
                            block_on_cancellable_pair(
                                iface.interrupt_in(ep_addr, RequestBuffer::new(ep_pkt_size)),
                                &k_stop,
                                &g_stop,
                                None,
                            )
                        };
                        let Some(comp) = comp_opt else {
                            break;
                        };
                        match comp.into_result() {
                            Ok(data) if !data.is_empty() => {
                                let hex = RawKeyPacket::bytes_to_hex(&data);
                                let report_id = parser.has_ids.then_some(data[0]);
                                if let Ok(edges) = parser.decode(&data) {
                                    for (trigger, down) in edges {
                                        let parsed_usage = RawKeyPacket::parse_hid_trigger(&trigger);
                                        let raw_packet = RawKeyPacket {
                                            source: "captured".to_string(),
                                            transport: "usb_direct".to_string(),
                                            vendor: vid,
                                            product: pid,
                                            interface: Some(iface_num),
                                            report_id,
                                            usage_page: parsed_usage.map(|(p, _)| p),
                                            usage: parsed_usage.map(|(_, u)| u),
                                            press_hex: if down { hex.clone() } else { String::new() },
                                            release_hex: if down { String::new() } else { hex.clone() },
                                        };
                                        cb(SourceEvent::Key {
                                            trigger,
                                            down,
                                            raw_packet: Some(raw_packet),
                                        });
                                    }
                                }
                            }
                            Ok(_) => {}
                            Err(_) => {
                                k_stop.store(true, Ordering::SeqCst);
                                break;
                            }
                        }
                    }
                })
            {
                key_threads.push(h);
            }
        }

        let keys_full_ready = mi04_claimed;
        let keys_any_claimed = mi04_claimed || mi01_claimed;

        // Park mouse interface 2 so air-mouse doesn't drift cursor (best effort).
        let _parked_mouse = claim_usb_interface(&device, USB_0416_MOUSE_INTERFACE).ok();

        // 2. Independently claim voice interface (`MI_03`) and perform initial handshake BEFORE reporting Ready
        let voice_iface = match claim_usb_interface(&device, USB_0416_VOICE_INTERFACE) {
            Ok(vi) => {
                let pipes = voice_pipes(&vi);
                let ready = Usb0416VoiceSession::ready_handshake_frame_for(variant);
                let res = send_voice_frame_with_timeout(
                    &vi,
                    pipes,
                    ready,
                    Duration::from_millis(1500),
                    &stop,
                );
                let in_kind = if pipes.in_bulk { "bulk" } else { "intr" };
                let out_kind = if pipes.out_bulk { "bulk" } else { "intr" };
                match res {
                    VoiceWriteOutcome::Sent(dur_ms) => {
                        log.line(&format!(
                            "mi03 claimed in=0x{:02X}({in_kind}) out=0x{:02X}({out_kind}) keys(mi01={mi01_claimed},mi04={mi04_claimed}) ready_sync=ok({dur_ms}ms)",
                            pipes.in_ep, pipes.out_ep
                        ));
                        on_event(SourceEvent::CollectorDiagnostic {
                            stage: CollectorStage::VoiceClaimed,
                            interface: Some(USB_0416_VOICE_INTERFACE),
                            errno: None,
                        });
                        Some((vi, pipes))
                    }
                    VoiceWriteOutcome::TimedOut(dur_ms) => {
                        log.line(&format!(
                            "mi03 ready_sync timeout({dur_ms}ms) in=0x{:02X}({in_kind}) out=0x{:02X}({out_kind})",
                            pipes.in_ep, pipes.out_ep
                        ));
                        on_event(SourceEvent::CollectorDiagnostic {
                            stage: CollectorStage::CommandFailed,
                            interface: Some(USB_0416_VOICE_INTERFACE),
                            errno: None,
                        });
                        None
                    }
                    VoiceWriteOutcome::Failed { err, dur_ms, .. } => {
                        log.line(&format!(
                            "mi03 ready_sync failed({dur_ms}ms) in=0x{:02X}({in_kind}) out=0x{:02X}({out_kind}) err={err}",
                            pipes.in_ep, pipes.out_ep
                        ));
                        on_event(SourceEvent::CollectorDiagnostic {
                            stage: CollectorStage::CommandFailed,
                            interface: Some(USB_0416_VOICE_INTERFACE),
                            errno: None,
                        });
                        None
                    }
                }
            }
            Err(err) => {
                log.line(&format!(
                    "mi03 claim failed keys(mi01={mi01_claimed},mi04={mi04_claimed}) err={err}"
                ));
                on_event(SourceEvent::CollectorDiagnostic {
                    stage: CollectorStage::VoiceClaimFailed,
                    interface: Some(USB_0416_VOICE_INTERFACE),
                    errno: err.raw_os_error(),
                });
                None
            }
        };
        let voice_claimed = voice_iface.is_some();

        if !keys_any_claimed && !voice_claimed {
            keys_stop.store(true, Ordering::SeqCst);
            let (keys_err, voice_err) = (
                ChannelHealth::Unavailable {
                    code: HealthCode::DriverInterfaceInactive,
                    hint: "接收器按键与语音接口均未打开，请拔插接收器后重试。".to_string(),
                },
                ChannelHealth::Unavailable {
                    code: HealthCode::VoiceChannelUnavailable,
                    hint: "请拔插接收器后重试。".to_string(),
                },
            );
            on_event(SourceEvent::StatusChanged(SourceStatus {
                source_id: source_id.clone(),
                transport: TransportKind::UsbDirect,
                keys: keys_err,
                voice: voice_err,
                exclusive_keys: false,
            }));
            sleep_interruptible(&stop, Duration::from_millis(2000));
            continue;
        }

        let keys_health = if keys_full_ready {
            ChannelHealth::Ready
        } else if mi01_claimed {
            ChannelHealth::Unavailable {
                code: HealthCode::DriverInterfaceInactive,
                hint: "仅打开了媒体键接口（MI_01），完整按键接口（MI_04）尚未激活，请拔插一次接收器。".to_string(),
            }
        } else {
            ChannelHealth::Unavailable {
                code: HealthCode::DriverInterfaceInactive,
                hint: "按键独占接口（MI_04）暂未打开，请拔插一次接收器。".to_string(),
            }
        };

        on_event(SourceEvent::StatusChanged(SourceStatus {
            source_id: source_id.clone(),
            transport: TransportKind::UsbDirect,
            keys: keys_health.clone(),
            voice: if voice_claimed {
                ChannelHealth::Ready
            } else {
                ChannelHealth::Unavailable {
                    code: HealthCode::VoiceChannelUnavailable,
                    hint: "遥控器麦克风接口（MI_03）暂未打开，按键仍可正常使用。".to_string(),
                }
            },
            exclusive_keys: keys_full_ready,
        }));

        if let Some((v_iface, pipes)) = voice_iface {
            let voice_stop = Arc::new(AtomicBool::new(false));
            run_voice_loop(
                v_iface,
                pipes,
                variant,
                &stop,
                &keys_stop,
                &voice_stop,
                &voice_rx,
                start_epoch,
                &on_event,
                &log,
            );
            // If voice failed while keys are still alive, keep serving keys degraded instead of killing keys!
            if !stop.load(Ordering::Relaxed)
                && !keys_stop.load(Ordering::Relaxed)
                && !usb0416_paused()
                && keys_any_claimed
            {
                on_event(SourceEvent::StatusChanged(SourceStatus {
                    source_id: source_id.clone(),
                    transport: TransportKind::UsbDirect,
                    keys: keys_health,
                    voice: ChannelHealth::Unavailable {
                        code: HealthCode::VoiceChannelUnavailable,
                        hint: "遥控器语音通道已中断，按键仍可正常使用；请拔插接收器恢复语音。".to_string(),
                    },
                    exclusive_keys: keys_full_ready,
                }));
                while !stop.load(Ordering::Relaxed)
                    && !keys_stop.load(Ordering::Relaxed)
                    && !usb0416_paused()
                {
                    thread::sleep(Duration::from_millis(120));
                }
            }
        } else {
            // Keys-only degraded loop: keep running until disconnect, shutdown or pause
            while !stop.load(Ordering::Relaxed)
                && !keys_stop.load(Ordering::Relaxed)
                && !usb0416_paused()
            {
                thread::sleep(Duration::from_millis(120));
            }
        }

        keys_stop.store(true, Ordering::SeqCst);
        for h in &key_threads {
            h.thread().unpark();
        }
        for h in key_threads {
            let _ = h.join();
        }
        on_event(SourceEvent::Disconnected);
        sleep_interruptible(&stop, Duration::from_millis(1000));
    }
}

fn claim_usb_interface(device: &nusb::Device, iface_num: u8) -> Result<nusb::Interface, nusb::Error> {
    #[cfg(target_os = "linux")]
    {
        device
            .detach_and_claim_interface(iface_num)
            .or_else(|_| device.claim_interface(iface_num))
    }
    #[cfg(not(target_os = "linux"))]
    {
        device.claim_interface(iface_num)
    }
}

/// Extract exact HID Report Descriptor length (descriptor type 0x22 inside 0x21 HID descriptor),
/// matching 0.3.2 `Capture.c:report_length`.
fn hid_report_descriptor_length(iface: &nusb::Interface) -> Option<u16> {
    for alt in iface.descriptors() {
        for desc in alt.descriptors() {
            let raw: &[u8] = &desc;
            if raw.len() >= 9 && raw[1] == 0x21 {
                let count = usize::from(raw[5]);
                for i in 0..count {
                    let off = 6 + i * 3;
                    if off + 3 <= raw.len() && raw[off] == 0x22 {
                        let size = u16::from_le_bytes([raw[off + 1], raw[off + 2]]);
                        if size > 0 && size <= 1024 {
                            return Some(size);
                        }
                    }
                }
            }
        }
    }
    None
}

/// The voice interface's pipes, from its own descriptor (receiver batches differ).
fn voice_pipes(iface: &nusb::Interface) -> Usb0416VoicePipes {
    use nusb::transfer::EndpointType;
    let endpoints: Vec<(u8, UsbPipeKind)> = iface
        .descriptors()
        .filter(|alt| alt.alternate_setting() == 0)
        .flat_map(|alt| {
            alt.endpoints()
                .map(|e| {
                    let kind = match e.transfer_type() {
                        EndpointType::Bulk => UsbPipeKind::Bulk,
                        EndpointType::Interrupt => UsbPipeKind::Interrupt,
                        _ => UsbPipeKind::Other,
                    };
                    (e.address(), kind)
                })
                .collect::<Vec<_>>()
        })
        .collect();
    usb_0416_voice_pipes(&endpoints)
}

enum VoiceWriteOutcome {
    Sent(u64),
    TimedOut(u64),
    Failed {
        err: String,
        dur_ms: u64,
        disconnected: bool,
    },
}

fn send_voice_frame_with_timeout(
    iface: &nusb::Interface,
    pipes: Usb0416VoicePipes,
    frame: Vec<u8>,
    timeout: Duration,
    stop: &AtomicBool,
) -> VoiceWriteOutcome {
    static NEVER_STOP: AtomicBool = AtomicBool::new(false);
    let started = Instant::now();
    let deadline = Some(started + timeout);
    let comp_opt = if pipes.out_bulk {
        block_on_cancellable_pair(
            iface.bulk_out(pipes.out_ep, frame),
            stop,
            &NEVER_STOP,
            deadline,
        )
    } else {
        block_on_cancellable_pair(
            iface.interrupt_out(pipes.out_ep, frame),
            stop,
            &NEVER_STOP,
            deadline,
        )
    };
    let dur_ms = started.elapsed().as_millis() as u64;
    let Some(comp) = comp_opt else {
        return VoiceWriteOutcome::TimedOut(dur_ms);
    };
    match comp.into_result() {
        Ok(_) => VoiceWriteOutcome::Sent(dur_ms),
        Err(err) => VoiceWriteOutcome::Failed {
            disconnected: matches!(err, nusb::transfer::TransferError::Disconnected),
            err: format!("{err:?}"),
            dur_ms,
        },
    }
}

#[derive(Default)]
struct VoiceLoopDiag {
    take_start_ms: Option<u64>,
    first_audio_logged: bool,
    ignored_audio_count: u32,
    idle_sync_failures: u32,
    last_frames: u32,
    last_gaps: u32,
    last_implicit: bool,
}

#[allow(clippy::too_many_arguments)]
fn run_voice_loop(
    iface: nusb::Interface,
    pipes: Usb0416VoicePipes,
    variant: Usb0416Variant,
    stop: &Arc<AtomicBool>,
    keys_stop: &Arc<AtomicBool>,
    voice_stop: &Arc<AtomicBool>,
    voice_rx: &Receiver<bool>,
    epoch: Instant,
    on_event: &Arc<dyn Fn(SourceEvent) + Send + Sync>,
    log: &Usb0416Log,
) {
    let mut proto = Usb0416VoiceSession::new_with_variant(variant);
    let mut diag = VoiceLoopDiag::default();

    let (pkt_tx, pkt_rx) = mpsc::sync_channel::<Vec<u8>>(64);
    let r_iface = iface.clone();
    let r_stop = Arc::clone(stop);
    let r_vstop = Arc::clone(voice_stop);
    let r_on_event = Arc::clone(on_event);
    let r_log = log.clone();
    let reader = thread::Builder::new()
        .name("remotehub-usb-voice-in".to_string())
        .spawn(move || {
            while !r_stop.load(Ordering::Acquire) && !r_vstop.load(Ordering::Acquire) {
                let read = if pipes.in_bulk {
                    r_iface.bulk_in(pipes.in_ep, RequestBuffer::new(64))
                } else {
                    r_iface.interrupt_in(pipes.in_ep, RequestBuffer::new(64))
                };
                let Some(comp) = block_on_cancellable_pair(read, &r_stop, &r_vstop, None) else {
                    break;
                };
                match comp.into_result() {
                    Ok(buf) if !buf.is_empty() => {
                        if matches!(pkt_tx.try_send(buf), Err(mpsc::TrySendError::Full(_))) {
                            r_on_event(SourceEvent::VoiceDropped(1));
                        }
                    }
                    Ok(_) => {}
                    Err(err) => {
                        r_log.line(&format!("voice_in err={err:?}"));
                        r_vstop.store(true, Ordering::SeqCst);
                        break;
                    }
                }
            }
        })
        .ok();

    while !stop.load(Ordering::Acquire)
        && !keys_stop.load(Ordering::Acquire)
        && !voice_stop.load(Ordering::Acquire)
        && !usb0416_paused()
    {
        let now_ms = epoch.elapsed().as_millis() as u64;
        while let Ok(req) = voice_rx.try_recv() {
            let before = proto.phase();
            log.line(&format!(
                "req {} phase={before:?}",
                if req { "start" } else { "stop" }
            ));
            let ev = if req {
                proto.request_start(now_ms)
            } else {
                proto.request_stop(now_ms)
            };
            if !flush_voice_events(
                &iface,
                pipes,
                &mut proto,
                before,
                ev,
                now_ms,
                stop,
                on_event,
                log,
                &mut diag,
                if req { "req_start" } else { "req_stop" },
            ) {
                voice_stop.store(true, Ordering::SeqCst);
                break;
            }
        }
        match pkt_rx.recv_timeout(Duration::from_millis(50)) {
            Ok(pkt) => {
                let now_ms = epoch.elapsed().as_millis() as u64;
                let before = proto.phase();
                let ev = proto.feed_report(&pkt, now_ms);
                let after = proto.phase();
                if is_audio_frame(&pkt) {
                    let seq = audio_frame_seq(&pkt);
                    let filler = seq == Some(u32::MAX);
                    if matches!(
                        before,
                        Usb0416Phase::HandshakeStep1 | Usb0416Phase::HandshakeStep2
                    ) && after == Usb0416Phase::Streaming
                    {
                        log.line(&format!(
                            "audio_started_implicit from={before:?} len={} filler={filler} seq={seq:?} hdr={}",
                            pkt.len(),
                            hex_slice(&pkt, 6)
                        ));
                        diag.take_start_ms = Some(now_ms);
                        diag.first_audio_logged = false;
                        diag.last_frames = 0;
                        diag.last_gaps = 0;
                        diag.last_implicit = true;
                        if diag.ignored_audio_count > 0 {
                            log.line(&format!(
                                "audio_ignored_total count={}",
                                diag.ignored_audio_count
                            ));
                            diag.ignored_audio_count = 0;
                        }
                    }
                    if after == Usb0416Phase::Streaming && !filler {
                        if !diag.first_audio_logged {
                            let elapsed = diag
                                .take_start_ms
                                .map_or(0, |t0| now_ms.saturating_sub(t0));
                            log.line(&format!(
                                "audio_first seq={seq:?} after_start_ms={elapsed}"
                            ));
                            diag.first_audio_logged = true;
                        }
                        diag.last_frames = proto.audio_frames;
                        diag.last_gaps = proto.gaps;
                        diag.last_implicit = proto.is_implicit_stream();
                    } else if before != Usb0416Phase::Streaming && after != Usb0416Phase::Streaming {
                        diag.ignored_audio_count = diag.ignored_audio_count.saturating_add(1);
                        if diag.ignored_audio_count == 1 {
                            log.line(&format!(
                                "audio_ignored phase={before:?} len={} filler={filler} seq={seq:?}",
                                pkt.len()
                            ));
                        }
                    }
                } else {
                    log.line(&format!(
                        "in len={} phase={before:?}->{after:?} hex={}",
                        pkt.len(),
                        hex_slice(&pkt, 16)
                    ));
                    if before == Usb0416Phase::HandshakeStep2 && after == Usb0416Phase::Streaming {
                        log.line("audio_started explicit");
                        diag.take_start_ms = Some(now_ms);
                        diag.first_audio_logged = false;
                        diag.last_frames = 0;
                        diag.last_gaps = 0;
                        diag.last_implicit = false;
                        if diag.ignored_audio_count > 0 {
                            log.line(&format!(
                                "audio_ignored_total count={}",
                                diag.ignored_audio_count
                            ));
                            diag.ignored_audio_count = 0;
                        }
                    }
                }
                if !flush_voice_events(
                    &iface,
                    pipes,
                    &mut proto,
                    before,
                    ev,
                    now_ms,
                    stop,
                    on_event,
                    log,
                    &mut diag,
                    "in_report",
                ) {
                    voice_stop.store(true, Ordering::SeqCst);
                    break;
                }
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
        let now_ms = epoch.elapsed().as_millis() as u64;
        let before = proto.phase();
        let ev = proto.tick(now_ms);
        if !flush_voice_events(
            &iface,
            pipes,
            &mut proto,
            before,
            ev,
            now_ms,
            stop,
            on_event,
            log,
            &mut diag,
            "tick",
        ) {
            voice_stop.store(true, Ordering::SeqCst);
            break;
        }
    }

    log.line(&format!(
        "voice_loop_exit phase={:?} stop={} keys_stop={} voice_stop={} paused={}",
        proto.phase(),
        stop.load(Ordering::Acquire),
        keys_stop.load(Ordering::Acquire),
        voice_stop.load(Ordering::Acquire),
        usb0416_paused()
    ));

    // Explicitly close session so remote LED never stays stuck on, then cancel & join reader promptly (R5-19).
    static NO_STOP: AtomicBool = AtomicBool::new(false);
    let _ = send_voice_frame_with_timeout(
        &iface,
        pipes,
        Usb0416VoiceSession::stop_frame(),
        Duration::from_millis(VOICE_STOP_TIMEOUT_MS),
        &NO_STOP,
    );
    voice_stop.store(true, Ordering::SeqCst);
    if let Some(h) = reader {
        h.thread().unpark();
        let _ = h.join();
    }
}

#[allow(clippy::too_many_arguments)]
fn flush_voice_events(
    iface: &nusb::Interface,
    pipes: Usb0416VoicePipes,
    proto: &mut Usb0416VoiceSession,
    phase_before: Usb0416Phase,
    ev: remotehub_core::protocols::ReportEvents,
    now_ms: u64,
    stop: &AtomicBool,
    on_event: &Arc<dyn Fn(SourceEvent) + Send + Sync>,
    log: &Usb0416Log,
    diag: &mut VoiceLoopDiag,
    origin: &str,
) -> bool {
    for warn in &ev.warnings {
        log.line(&format!(
            "warn origin={origin} phase={phase_before:?}->{:?} msg={warn}",
            proto.phase()
        ));
    }
    let implicit = proto.is_implicit_stream();
    for cmd in ev.commands {
        let cmd_hex = hex_slice(&cmd, 4);
        let policy = voice_command_policy(&cmd, phase_before, implicit);
        match send_voice_frame_with_timeout(iface, pipes, cmd, policy.timeout, stop) {
            VoiceWriteOutcome::Sent(dur_ms) => {
                if policy.is_idle_sync {
                    if diag.idle_sync_failures > 0 {
                        log.line(&format!("out {cmd_hex} idle_sync recovered dur_ms={dur_ms}"));
                        diag.idle_sync_failures = 0;
                    }
                } else {
                    log.line(&format!(
                        "out {cmd_hex} origin={origin} phase={phase_before:?} implicit={implicit} ok dur_ms={dur_ms}"
                    ));
                }
            }
            VoiceWriteOutcome::TimedOut(dur_ms) => {
                if stop.load(Ordering::Acquire) {
                    return false;
                }
                log.line(&format!(
                    "out {cmd_hex} origin={origin} phase={phase_before:?} implicit={implicit} timeout dur_ms={dur_ms}"
                ));
                if policy.is_keepalive {
                    proto.note_keepalive_failed();
                } else if policy.is_idle_sync {
                    diag.idle_sync_failures = diag.idle_sync_failures.saturating_add(1).min(5);
                    let backoff = idle_sync_backoff_ms(diag.idle_sync_failures);
                    proto.note_idle_sync_backoff(now_ms, backoff);
                    log.line(&format!("idle_sync_backoff_ms={backoff}"));
                }
            }
            VoiceWriteOutcome::Failed {
                err,
                dur_ms,
                disconnected,
            } => {
                log.line(&format!(
                    "out {cmd_hex} origin={origin} phase={phase_before:?} implicit={implicit} err={err} disconnected={disconnected} dur_ms={dur_ms}"
                ));
                if disconnected {
                    return false;
                }
                if policy.is_keepalive {
                    proto.note_keepalive_failed();
                } else if policy.is_idle_sync {
                    diag.idle_sync_failures = diag.idle_sync_failures.saturating_add(1).min(5);
                    let backoff = idle_sync_backoff_ms(diag.idle_sync_failures);
                    proto.note_idle_sync_backoff(now_ms, backoff);
                    log.line(&format!("idle_sync_backoff_ms={backoff}"));
                }
            }
        }
    }
    if let Some(down) = ev.receiver_voice_key {
        on_event(SourceEvent::ReceiverVoiceKey { down });
    }
    match ev.voice {
        Some(true) => on_event(SourceEvent::VoiceStart),
        Some(false) => {
            let span_ms = diag
                .take_start_ms
                .take()
                .map_or(0, |t0| now_ms.saturating_sub(t0));
            log.line(&format!(
                "take_end origin={origin} frames={} gaps={} implicit={} span_ms={span_ms} warnings={:?}",
                diag.last_frames, diag.last_gaps, diag.last_implicit, ev.warnings
            ));
            diag.first_audio_logged = false;
            diag.last_frames = 0;
            diag.last_gaps = 0;
            diag.last_implicit = false;
            on_event(SourceEvent::VoiceEnd);
        }
        None => {}
    }
    if ev.dropped_frames > 0 {
        on_event(SourceEvent::VoiceDropped(ev.dropped_frames));
    }
    if !ev.pcm_16k.is_empty() {
        on_event(SourceEvent::VoicePcm16k(ev.pcm_16k));
    }
    true
}

fn sleep_interruptible(stop: &AtomicBool, total: Duration) {
    let step = Duration::from_millis(50);
    let mut rem = total;
    while !stop.load(Ordering::Relaxed) && !rem.is_zero() {
        let d = rem.min(step);
        thread::sleep(d);
        rem = rem.saturating_sub(d);
    }
}

/// Cancellable single-future `block_on` for synchronous `nusb` transfers so stopping or recovering
/// immediately drops the pending URB and unblocks idle endpoints (R5-19).
fn block_on_cancellable_pair<F: std::future::Future>(
    fut: F,
    stop_a: &AtomicBool,
    stop_b: &AtomicBool,
    deadline: Option<Instant>,
) -> Option<F::Output> {
    use std::task::{Context, Poll, Wake, Waker};
    struct ThreadWaker(thread::Thread);
    impl Wake for ThreadWaker {
        fn wake(self: Arc<Self>) {
            self.0.unpark();
        }
    }
    let waker = Waker::from(Arc::new(ThreadWaker(thread::current())));
    let mut cx = Context::from_waker(&waker);
    let mut fut = std::pin::pin!(fut);
    loop {
        if stop_a.load(Ordering::Acquire) || stop_b.load(Ordering::Acquire) {
            return None;
        }
        if let Some(dl) = deadline {
            if Instant::now() >= dl {
                return None;
            }
        }
        match fut.as_mut().poll(&mut cx) {
            Poll::Ready(val) => return Some(val),
            Poll::Pending => {
                let wait = deadline
                    .map(|dl| {
                        dl.saturating_duration_since(Instant::now())
                            .min(Duration::from_millis(25))
                    })
                    .unwrap_or_else(|| Duration::from_millis(25));
                thread::park_timeout(wait);
            }
        }
    }
}

#[cfg(test)]
mod usb_0416_diag_tests {
    use super::*;

    #[test]
    fn command_policy_matches_macos_xfda400_timeouts_and_idle_backoff() {
        let stop = voice_command_policy(&[0x01, 0x01, 0x00, 0x00], Usb0416Phase::Streaming, false);
        assert_eq!(stop.timeout, Duration::from_millis(250));
        assert!(!stop.is_keepalive && !stop.is_idle_sync);

        let ka_impl = voice_command_policy(&[0x01, 0x0A, 0x54, 0x45], Usb0416Phase::Streaming, true);
        assert_eq!(ka_impl.timeout, Duration::from_millis(150));
        assert!(ka_impl.is_keepalive);

        let ka_expl = voice_command_policy(&[0x01, 0x0A, 0x54, 0x45], Usb0416Phase::Streaming, false);
        assert_eq!(ka_expl.timeout, Duration::from_millis(150));
        assert!(ka_expl.is_keepalive);

        let busy_ack = voice_command_policy(&[0x01, 0x82, 0x01, 0x00], Usb0416Phase::Streaming, true);
        assert_eq!(busy_ack.timeout, Duration::from_millis(250));
        assert!(!busy_ack.is_keepalive && !busy_ack.is_idle_sync);

        let ack_impl = voice_command_policy(&[0x01, 0x01, 0x01, 0x00], Usb0416Phase::HandshakeStep1, true);
        assert_eq!(ack_impl.timeout, Duration::from_millis(150));

        let idle = voice_command_policy(&[0x01, 0x08, 0x01, 0x00], Usb0416Phase::Idle, false);
        assert!(idle.is_idle_sync);
        let hs = voice_command_policy(&[0x01, 0x08, 0x01, 0x00], Usb0416Phase::HandshakeStep1, false);
        assert!(!hs.is_idle_sync);

        assert_eq!(idle_sync_backoff_ms(1), 20_000);
        assert_eq!(idle_sync_backoff_ms(2), 40_000);
        assert_eq!(idle_sync_backoff_ms(3), 80_000);
        assert_eq!(idle_sync_backoff_ms(4), 160_000);
        assert_eq!(idle_sync_backoff_ms(5), 300_000);
        assert_eq!(idle_sync_backoff_ms(9), 300_000);
    }

    #[test]
    fn usb_0416_log_writes_and_rotates_at_cap() {
        let dir = std::env::temp_dir().join(format!("remotehub-usb0416-log-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let log = Usb0416Log::new(Some(dir.clone()));
        log.line("mi03 claimed in=0x82(intr) out=0x03(intr)");
        let path = dir.join("usb-0416.log");
        let text = std::fs::read_to_string(&path).expect("log written");
        assert!(text.contains("mi03 claimed in=0x82(intr) out=0x03(intr)"));

        // Seed past 512 KiB cap and confirm next write rotates to `.log.1`.
        std::fs::write(&path, vec![b'x'; USB_0416_LOG_MAX_BYTES as usize]).unwrap();
        log.line("after rotation");
        assert!(dir.join("usb-0416.log.1").exists());
        let fresh = std::fs::read_to_string(&path).unwrap();
        assert!(fresh.contains("after rotation"));
        assert!(fresh.len() < 256);

        let _ = std::fs::remove_dir_all(&dir);
    }
}

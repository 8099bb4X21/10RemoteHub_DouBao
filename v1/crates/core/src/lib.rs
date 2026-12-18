//! `remotehub-core`: Platform-independent engine for 10RemoteHub 1.0.
//!
//! Shared identically across desktop (macOS, Windows, Linux) and mobile (Android, iOS).

pub mod asr;
pub mod bt_trace;
pub mod diagnostics;
pub mod gestures;
pub mod hid_reports;
pub mod model;
pub mod nine_key;
pub mod photo;
pub mod protocols;
pub mod recovered_keys;
pub mod source;
pub mod system_ble_voice;
pub mod updater;

pub use diagnostics::{CollectorStage, DiagnosticEvent, DiagnosticRing, ErrorReason};
pub use gestures::{GestureEvent, HoldTracker, KeyGesture};
pub use hid_reports::{HidError, HidReports};
pub use model::{
    Action, AppLayer, BACKUP_FORMAT_V1, Button, Connection, ImportSummary, ImportedConfigPayload,
    Profile, RawKeyPacket, Remote, RemoteBackupBundle, RemoteLibrary, parse_import_json,
};
pub use nine_key::{Candidate, Composition, InputMode, PinyinDictionary};
pub use photo::{Homography, PhotoError, Point2, rectified_size, rectify_rgba8};
pub use protocols::{
    AtvVoiceSession, Fiber0dSession, GenericBleSession, ProtocolError, ReportEvents,
    Usb0416VoiceSession, VoiceProtocolId,
};
pub use source::{ChannelHealth, HealthCode, InputSource, SourceError, SourceEvent, SourceStatus, TransportKind};
pub use updater::{
    DEFAULT_RELEASES_PAGE_URL, DEFAULT_UPDATE_FEED_URL, OFFICIAL_SITE_DOWNLOAD_BASE,
    OFFICIAL_SITE_LATEST_FEED_URL, ReleaseInfo, SemVer, UpdateError, UpdatePreferences,
    current_platform_target, default_update_feed_sources, github_download_sources,
    is_newer_version, official_site_download_url, parse_release_manifest,
    parse_sha256sums_for_asset,
};

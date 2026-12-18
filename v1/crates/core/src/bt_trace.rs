//! BT_UR02 调试日志：与其它常驻日志相互独立的一组详细事件日志（`logs/bt-ur02.log`）。
//!
//! 设计要点：
//! - 面板里单独一个开关（Tauri 命令 `set_bt_trace` / `bt_trace_state`），默认关闭；开关状态
//!   持久化在 `logs/bt-ur02.level`，重启保持。关闭时每个调用点只做一次原子读：不格式化、不碰磁盘。
//! - 写入用 `try_lock`：按键 / 音频线程上宁可丢一行，也不阻塞输入或音频。
//! - 每行格式：`ts=<unix秒.毫秒> utc=<HH:MM:SS.mmm> thread=<线程名> event=<名字> <字段...>`。
//! - `<配置目录>/logs/bt-ur02.log` 超过 4 MiB 轮转为 `bt-ur02.log.1`（只保留一份历史）。
//! - 隐私边界：不写按键文本内容、不写音频；文本类动作只写长度；错误信息里的换行会被压平。

use std::fs::{File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

/// 单个日志文件上限；超过后轮转为 `bt-ur02.log.1`。
const MAX_LOG_BYTES: u64 = 4 * 1024 * 1024;
const LOG_FILE_NAME: &str = "bt-ur02.log";
const LEVEL_FILE_NAME: &str = "bt-ur02.level";

struct TraceWriter {
    file: File,
    written: u64,
}

/// 日志目录（`<配置目录>/logs`）；由桌面端启动时通过 [`init`] 注入，未注入时事件直接丢弃。
static LOG_DIR: Mutex<Option<PathBuf>> = Mutex::new(None);
static ENABLED: AtomicBool = AtomicBool::new(false);
static WRITER: Mutex<Option<TraceWriter>> = Mutex::new(None);

/// 全局开关是否打开（调用点先查它，关闭时零开销）。
pub fn enabled() -> bool {
    ENABLED.load(Ordering::Acquire)
}

/// 桌面端启动时调用一次：记住日志目录，并读取上次保存的开关状态（没有记录时默认关闭）。
pub fn init(log_dir: &Path) {
    let log_dir = log_dir.to_path_buf();
    let persisted_on = std::fs::read_to_string(log_dir.join(LEVEL_FILE_NAME))
        .map(|s| s.trim() == "on")
        .unwrap_or(false);
    if let Ok(mut guard) = LOG_DIR.lock() {
        *guard = Some(log_dir);
    }
    apply_enabled(persisted_on);
}

/// 打开 / 关闭调试日志，并把状态写入 `logs/bt-ur02.level`，下次启动保持。
pub fn set_enabled(enabled: bool) {
    let dir = log_dir();
    if let Some(dir) = dir {
        let _ = std::fs::create_dir_all(&dir);
        let text = if enabled { "on\n" } else { "off\n" };
        let _ = std::fs::write(dir.join(LEVEL_FILE_NAME), text);
    }
    apply_enabled(enabled);
}

/// 当前状态：`(是否开启, 日志文件路径)`；桌面端未初始化时路径为 `None`。
pub fn state() -> (bool, Option<String>) {
    let path = log_dir().map(|d| d.join(LOG_FILE_NAME).display().to_string());
    (enabled(), path)
}

fn log_dir() -> Option<PathBuf> {
    LOG_DIR.lock().ok().and_then(|g| g.clone())
}

fn apply_enabled(enabled: bool) {
    ENABLED.store(enabled, Ordering::Release);
    if !enabled {
        if let Ok(mut guard) = WRITER.lock() {
            *guard = None;
        }
    }
}

/// 追加一行事件日志。关闭时直接返回；开启但写锁被占用时丢行，绝不阻塞调用线程。
pub fn event(name: &str, fields: &str) {
    if !enabled() {
        return;
    }
    let line = format_line(name, fields);
    let Ok(mut guard) = WRITER.try_lock() else {
        return;
    };
    if write_line(&mut guard, line.as_bytes()).is_err() {
        // 写失败（磁盘满、文件被占用等）：丢掉句柄，下次事件再重试打开。
        *guard = None;
    }
}

fn format_line(name: &str, fields: &str) -> String {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    let secs = now.as_secs();
    let millis = now.subsec_millis();
    let day_secs = secs % 86_400;
    let utc = format!(
        "{:02}:{:02}:{:02}.{:03}",
        day_secs / 3600,
        (day_secs % 3600) / 60,
        day_secs % 60,
        millis
    );
    let thread = std::thread::current();
    let thread_name = thread.name().unwrap_or("unnamed").replace(char::is_whitespace, "_");
    // 字段里的换行压成空格，保证一条事件严格占一行。
    let fields = fields.replace(['\n', '\r'], " ");
    let fields = fields.trim();
    if fields.is_empty() {
        format!("ts={secs}.{millis:03} utc={utc} thread={thread_name} event={name}\n")
    } else {
        format!("ts={secs}.{millis:03} utc={utc} thread={thread_name} event={name} {fields}\n")
    }
}

fn open_writer(dir: &Path) -> std::io::Result<TraceWriter> {
    let _ = std::fs::create_dir_all(dir);
    let file = OpenOptions::new()
        .create(true)
        .append(true)
        .open(dir.join(LOG_FILE_NAME))?;
    let written = file.metadata().map(|m| m.len()).unwrap_or(0);
    Ok(TraceWriter { file, written })
}

fn write_line(writer: &mut Option<TraceWriter>, bytes: &[u8]) -> std::io::Result<()> {
    let Some(dir) = log_dir() else {
        return Ok(());
    };
    if writer.is_none() {
        *writer = Some(open_writer(&dir)?);
    }
    let needs_rotate = writer
        .as_ref()
        .is_some_and(|w| w.written >= MAX_LOG_BYTES);
    if needs_rotate {
        *writer = None;
        let _ = std::fs::rename(dir.join(LOG_FILE_NAME), dir.join(format!("{LOG_FILE_NAME}.1")));
        *writer = Some(open_writer(&dir)?);
    }
    if let Some(w) = writer.as_mut() {
        w.file.write_all(bytes)?;
        w.written += bytes.len() as u64;
    }
    Ok(())
}

/// 记一条 BT_UR02 调试事件：`bt_trace_event!("uhid_send", "op=send down={} keys={}", down, keys)`。
/// 第一参数是事件名（字面量），其余参数同 `format!`；关闭开关时连格式化都不会执行。
#[macro_export]
macro_rules! bt_trace_event {
    ($event:literal $(, $($arg:tt)*)?) => {{
        if $crate::bt_trace::enabled() {
            $crate::bt_trace::event($event, &::std::format!($($($arg)*)?));
        }
    }};
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn toggle_persists_and_events_append_one_line_each() {
        let dir = std::env::temp_dir().join(format!("remotehub-bt-trace-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        init(&dir);
        assert!(!enabled(), "默认关闭");

        // 关闭时不写任何东西
        event("inject", "op=send_keys");
        assert!(!dir.join(LOG_FILE_NAME).exists());

        set_enabled(true);
        assert!(enabled());
        event("uhid_send", "op=send down=true keys=ralt");
        event("inject_fail", "op=send_keys err=line1\nline2");

        let text = std::fs::read_to_string(dir.join(LOG_FILE_NAME)).expect("日志文件应已创建");
        let lines: Vec<&str> = text.lines().collect();
        assert_eq!(lines.len(), 2, "一条事件一行：{text}");
        assert!(lines[0].contains("event=uhid_send op=send down=true keys=ralt"), "{}", lines[0]);
        assert!(lines[1].contains("event=inject_fail op=send_keys err=line1 line2"), "{}", lines[1]);

        // 重新 init 应恢复上次保存的开启状态
        apply_enabled(false);
        init(&dir);
        assert!(enabled(), "重启后保持开启");

        set_enabled(false);
        assert!(!enabled());
        assert_eq!(std::fs::read_to_string(dir.join(LEVEL_FILE_NAME)).unwrap().trim(), "off");
        let (on, path) = state();
        assert!(!on);
        assert!(path.unwrap().ends_with(LOG_FILE_NAME));

        let _ = std::fs::remove_dir_all(&dir);
    }
}

/**
 * 「录一段给开发者」: records what the remotes send while the user follows a few prompts, then
 * saves it with the usual log report as one file on the desktop.
 */

import { useCallback, useEffect, useRef, useState } from "react";
import { finishSignalRecording, signalRecordingProgress, startSignalRecording } from "../api";
import { useI18n } from "../i18n";
import { localizeBackendMessage } from "../i18n/backend";
import { useTopEscape } from "./Primitives";

const MAX_SECONDS = 60;

type Phase = "intro" | "recording" | "saving";

export function SignalRecordingModal({
  onClose,
  onSaved,
  onError,
}: {
  onClose: () => void;
  onSaved: (path: string) => void;
  onError: (message: string) => void;
}) {
  const { tr, tf } = useI18n();
  const [phase, setPhase] = useState<Phase>("intro");
  const [elapsed, setElapsed] = useState(0);
  const [lines, setLines] = useState(0);
  const phaseRef = useRef<Phase>(phase);
  phaseRef.current = phase;

  const finish = useCallback(
    async (save: boolean) => {
      if (phaseRef.current === "saving") return;
      phaseRef.current = "saving";
      setPhase("saving");
      try {
        const path = await finishSignalRecording(save);
        if (save && path) onSaved(path);
      } catch (e) {
        onError(localizeBackendMessage(String(e)));
      }
      onClose();
    },
    [onClose, onSaved, onError]
  );

  const start = async () => {
    try {
      await startSignalRecording();
      setElapsed(0);
      setLines(0);
      setPhase("recording");
    } catch (e) {
      onError(localizeBackendMessage(String(e)));
      onClose();
    }
  };

  useEffect(() => {
    if (phase !== "recording") return;
    const id = window.setInterval(() => {
      void signalRecordingProgress().then((p) => {
        if (!p || phaseRef.current !== "recording") return;
        setElapsed(Math.floor(p.elapsed_ms / 1000));
        // The first line only notes the start.
        setLines(Math.max(0, p.lines - 1));
        if (p.elapsed_ms >= MAX_SECONDS * 1000) void finish(true);
      });
    }, 500);
    return () => window.clearInterval(id);
  }, [phase, finish]);

  // Closing the app's window mid-recording discards it.
  useEffect(
    () => () => {
      if (phaseRef.current === "recording") void finishSignalRecording(false);
    },
    []
  );

  const cancel = () => {
    if (phase === "recording") void finish(false);
    else if (phase === "intro") onClose();
  };
  useTopEscape(cancel, phase !== "saving");

  const title = tr("录一段给开发者", "Record Signals for the Developer");
  return (
    <div className="rh-modal-backdrop is-top" role="dialog" aria-modal="true" aria-label={title}>
      <div className="rh-modal-card rh-modal-compact">
        <div className="rh-modal-head">
          <h3 className="rh-modal-title">{title}</h3>
        </div>
        <p className="rh-setting-desc" style={{ margin: 0, lineHeight: 1.55 }}>
          {tr(
            "点「开始录制」后照下面的顺序按遥控器，按完点「完成并保存」。软件会把这段时间遥控器发来的原始信号存成一个文件放到桌面，发给开发者即可。",
            "Press Start, then follow the steps below on the remote and press Save. The raw signals the remote sent are saved to one file on your desktop for the developer."
          )}
        </p>
        <ol className="rh-setting-desc" style={{ margin: "10px 0 0", paddingLeft: 20, lineHeight: 1.7 }}>
          <li>{tr("点按一次语音键，等 2 秒", "Tap the voice key once, wait 2 seconds")}</li>
          <li>{tr("按住语音键约 3 秒再松开，等 2 秒", "Hold the voice key about 3 seconds, release, wait 2 seconds")}</li>
          <li>{tr("按一下主页、返回、确定", "Press Home, Back and OK once each")}</li>
          <li>{tr("有问题的其他键也各按一下", "Press any other key that misbehaves")}</li>
        </ol>
        <p className="rh-setting-desc" style={{ margin: "10px 0 0", lineHeight: 1.55 }}>
          {tr(
            "录制期间按键照常生效。只记遥控器发来的信号，不录声音，不记电脑键盘。最长 60 秒。",
            "Keys keep working while recording. Only the remote's signals are kept — no audio, nothing from the computer keyboard. Up to 60 seconds."
          )}
        </p>
        {phase !== "intro" && (
          <p className="rh-setting-desc" role="status" style={{ margin: "10px 0 0", fontWeight: 600 }}>
            {phase === "saving"
              ? tr("正在保存…", "Saving…")
              : tf("正在录制 {s} / {max} 秒，已记下 {n} 条", "Recording {s} / {max} s — {n} lines so far", {
                  s: String(elapsed),
                  max: String(MAX_SECONDS),
                  n: String(lines),
                })}
          </p>
        )}
        <div className="rh-modal-footer">
          <button type="button" className="rh-btn" disabled={phase === "saving"} onClick={cancel}>
            {tr("取消", "Cancel")}
          </button>
          <div className="rh-modal-footer-right">
            {phase === "intro" ? (
              <button type="button" className="rh-btn is-primary" onClick={() => void start()}>
                {tr("开始录制", "Start")}
              </button>
            ) : (
              <button
                type="button"
                className="rh-btn is-primary"
                disabled={phase === "saving"}
                onClick={() => void finish(true)}
              >
                {tr("完成并保存", "Save")}
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

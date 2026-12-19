# UR02 遥控器语音机制（实测记录）

本文只写**日志与代码能对上**的事实，推断处明确标注。数据来自 2026-12-18 三轮实测（14:03–14:23）：

- 实验一 14:03：语音键=语音，主页=无动作
- 实验二 14:11：语音键=无动作，主页=语音
- 实验三 14:17–14:23：反复进出「补录按键」，观察语音键恢复/失灵

日志位置：

| 文件 | 内容 |
|---|---|
| `%LOCALAPPDATA%\RemoteHub\logs\bt-ur02.log` | App 事件（调试日志） |
| `%LOCALAPPDATA%\RemoteHub\logs\voice.log` | 每次录音的统计 |
| `%LOCALAPPDATA%\RemoteHub\logs\learn.log` | 补录按键（learn）开关与学习到的键 |
| `%APPDATA%\RemoteHub\logs\ble-system.log` | 电脑自带蓝牙 ATV 语音链路的原始收发（`ctl`=收到，`tx`=发出，`audio`=音频帧） |

---

## 1. 设备与链路

- 蓝牙名 `UR02`，地址 `A4:C1:38:A8:EC:D8`；learn.log 里设备标识 `os_hid_ble:0508:1980`（VID 0x0508 / PID 0x1980）。
- 走**电脑自带蓝牙 + ATV Voice 服务（AB5E0001）**，不是 USB 接收器，也不是 BLE dongle。
- 设备 PnP ID 原始字节：`01 08 05 80 19 00 00`。
- 音频 ADPCM 16 kHz，实测约 440 包/秒、8 KB/s（`audio 441 notes 8064 B in take 441`）。
- 代码里该链路 source id 为 `ble:system`。

## 2. 按键

| 按键 | HID 触发码 | 说明 |
|---|---|---|
| 语音键 | `hid:12:207`（Consumer 0xCF Voice Command） | 同时触发 BLE ATV 语音控制帧；**推流期间会静默**（见第 5 节） |
| 主页键 | `hid:12:547`（Consumer 0x223 AC Home） | 普通按下/抬起；实测按住约 1.7 秒；**推流期间仍然正常上报** |

## 3. 语音链路时序（不含按键，纯协议）

实测一帧不差的过程：

| 时刻（实验三 14:19:36 那次） | 方向 | 帧 | 含义 |
|---|---|---|---|
| 前 | 收到 | `ctl 08` | START_SEARCH：遥控器请求开麦 |
| +1ms | 发出 | `tx 0c 00` | MIC_OPEN：主机答应开麦 |
| +94ms | 收到 | `ctl 04 00 02 00` | AUDIO_START：reason 0、codec 2（ADPCM 16k）、stream id 0 |
| 之后 | 收到 | `audio …` ×约 440/秒 | 音频流 |
| 每 ~10 秒 | 发出 | `tx 0e 00` | MIC_EXTEND：主机续租 |
| 主机关闭时 | 发出 | `tx 0d 00` | MIC_CLOSE（按 stream id） |
| 主机关闭后 | 收到 | `ctl 00 00`（可能连发几十条） | 遥控器确认停流 |

关键点：

- **遥控器自己不会停流**。在三轮日志里，从未出现“没有主机 `tx 0d` 而遥控器自发 `ctl 00` 结束”的情况；`ctl 00` 的爆发都紧跟在主机 `tx 0d` 之后。
- 只要主机不发 MIC_CLOSE，遥控器就一直推流（实验一实测 **450 秒**），期间主机一直 `tx 0e 00` 续租。
- 因此 UR02 不是“按一次开、再按一次关”的 toggle：**开是遥控器按键，关只能靠主机**。

## 4. 语音键在推流期间会“静默”

这是第三轮实验最重要的发现，也是所有“按了没反应”现象的根因。

对比同一份 `ble-system.log`：

| 时段 | 遥控器状态 | 用户按语音键时日志 |
|---|---|---|
| 14:19:36 开流后 ~60 秒 | 推流中 | **没有任何 `ctl 08`**，只有 `tx 0e 00` 续租与 `audio` |
| 14:22:05（开流前） | 未推流 | `ctl 08` → `tx 0c00` → `ctl 04` 完整时序 |
| 补录按键期间 | 每次按下立即被主机 `0d` 关闭 | 每次都有 `ctl 08`（learn.log 同时记 `key hid:12:207 down/up from os_hid_ble:0508:1980`） |

也就是说：

- **麦克风流开着时，UR02 的语音键不再发任何东西**：不发 BLE `ctl 08`，App 也收不到 `hid:12:207`（`bt-ur02.log` 无 `event_key`）。
- 其它键不受影响：实验二 14:12:53 主页 `hid:12:547` 在推流期间照常上报。
- 由于语音键静默，“多按几次语音键结束推流”在物理上不可能——每一次按都被遥控器自己吞掉。

> 遗留的小不确定性：语音键是“遥控器根本不发 HID 报文”，还是“发了但被 App 的 Raw Input 抑制层挡掉”，现有日志无法区分。
> 决定性证据在 BLE 侧：`ctl 08` 也同样消失，而 BLE 通知不经过 OS 的键盘抑制，所以**至少 BLE 这一路确认是遥控器自己不发**。

## 5. 60 秒强制结束为什么会把语音键“弄死”

三个事实叠加：

1. `MAX_RECORD_MS = 60_000`，到点由 tick 线程结束 App 会话（`voice_stop` + `event_voice_end reason=expired`）；
2. 结束时会请求给遥控器发 MIC_CLOSE（`voice.log` 的 `link command active=false at 60032 ms`），但 **tick 线程的派发只给了 USB 采集器和 BLE dongle，漏了电脑自带蓝牙链路**（`lib.rs`，约 4827 行），所以 `ble-system.log` 里**没有 `tx 0d`**；
3. 流一直开着 → 语音键静默 → 用户按语音键既开不了新会话，也不会出现在按键界面。

于是现象就是：

```
60 秒到 → App 侧"语音已结束" → 遥控器麦克风仍然开着 → 语音键失效
```

**为什么进一次「补录按键」再退出就能恢复**：

- 进入补录按键会调用强制停止（`force_stop_voice`），而这条路径的派发**包含** `system_ble_voice`（`lib.rs` 约 2872 行）；
- 于是真正发出了 `tx 0d 00`，遥控器回 `ctl 00 00`，流关闭；
- 退出补录后语音键重新可用，下一次按下就能走完整的 `08 → 0c00 → 04` 流程。

日志证据（第三轮）：

| 时刻 | 事件 |
|---|---|
| 14:19:36 | `ctl 08 → tx 0c00 → ctl 04`，正常开流 |
| 14:20:36 | 60 秒上限，`voice_stop`；**无 `tx 0d`** |
| 14:20:36 – 14:21:44 | 用户多次按语音键：**无 `ctl 08`、无 `event_key`** |
| 14:21:44.786 | 进入补录按键，tick 侧强制停止 → `tx 0d 00`（14:21:44.799） |
| 14:21:44.812 | `voice_stream_end`，流关闭 |
| 14:22:05 | 再按语音键：`ctl 08 → tx 0c00 → ctl 04`，重新可用 |
| 14:23:05 | 又一次 60 秒上限，**仍无 `tx 0d`**；14:23:30 仍在 `audio` + `tx 0e00`（流还开着） |

## 6. 主机主动开麦：仍未验证

实验二里把主页设为「语音」，引擎确实按语音键处理了：

```
14:12:53.938 button 主页 down=true configured=true
14:12:53.938 voice_key down=true mode=Hold mic=Remote
14:12:55.624 voice_key down=false  → voice_finish owner=None
```

但同一时段的 `ble-system.log` 只有 `tx 0e00`（旧流续租），**没有 `tx 0c00`**：
按键路径的派发同样漏了 `system_ble_voice`（`lib.rs` 约 4652 行），主机开麦命令根本没发出去。
所以“UR02 是否接受主机主动 `0c 00` 开麦”**至今没有测到**，不能下结论。

## 7. 代码层根因（同一处缺口，两个方向）

| 派发点 | USB 0416 | BLE dongle | 电脑自带蓝牙（`system_ble_voice`） |
|---|---|---|---|
| Windows Raw Input 按键回调 | ✅ | ✅ | ✅（本次已补） |
| 运行 tick 线程 | ✅ | ✅ | ✅（本次已补） |
| 系统蓝牙事件回调 | — | — | ✅ |
| 学习模式 / 紧急停止 | ✅ | ✅ | ✅ |

修复前：按键触发的开麦、tick 触发的关麦都送不到 ATV 链路，只有事件回调和学习模式能发 `0d`。

## 8. 本次实现（语音键变普通键 + 主页按住说话）

1. **补派发**：Windows/macOS 的 Raw Input 回调与 tick 线程在 `!active || target == Ble` 时同时调用
   `system_ble_voice.set_voice_active(...)`。
2. **硬件语音键开关**（`AtvLink::set_hardware_voice_key`）：
   - 关闭后，遥控器自己的 `ctl 08` 不再换回 `MIC_OPEN`，遥控器不会推流；
   - 若遥控器仍然自己发 `04`（AUDIO_START），App 按 stream id 立刻 `0d` 关掉，不当成一次录音；
   - 主机主动开麦（任意按键映射成「语音」）走 `AtvVoiceSession::host_open()`，不受该开关限制。
3. **策略来源**：语音设置里的「语音键自动开麦」开关（`VoiceConfig.hardware_voice_key`，默认开启）。
   - 首版曾用「`role="voice"` 的按键是否映射到语音」自动判断，**失败**：把主页设成「语音」时
     UI 会把主页的 role 也改成 `voice`，判断误放行（日志里 `voice_stream_cmd … hardware_voice_key=true`，
     按语音键仍然 `atv_tx 0c00`）。
   - 现在改为显式开关：想禁就关掉，不依赖角色推断。
4. **新日志**（`bt-ur02.log`）：
   - `voice_dispatch source=key_hid|tick|ble_event active= target= gate=`：命令是否通过代际门并发出；
   - `voice_stream_cmd active= connected= hardware_voice_key= remote_streaming= take_active=`：命令是否到达 ATV 链路；
   - `voice_key_policy hardware_voice_key=`：硬件语音键开关变化；
   - `atv_ctl hex=…` / `atv_tx hex=…`：蓝牙收发帧（和 `ble-system.log` 对应）。

### 验证步骤（下一次实验）

1. 语音设置 → 「语音键自动开麦」关掉，按语音键：应只执行映射动作，**不应**出现
   `atv_tx 0c 00`、`ctl 04`、`voice_session_start`。
2. 主页设为「语音」，按住 2 秒再松手，期望：
   `voice_dispatch source=key_hid active=true` → `voice_stream_cmd active=true` → `atv_tx 0c 00`
   → `atv_ctl 04 00 02 xx` → `voice_session_start` → 松手 `voice_finish` → `voice_stream_cmd active=false`
   → `atv_tx 0d xx` → `atv_ctl 00 00`。
3. 60 秒上限：`voice_stop` 后必须看到 `atv_tx 0d xx`，且之后语音键仍然可用。

## 9. 实测验证（2026-12-18 14:53，派发修复版）

主页按住说话**已经跑通**：

```
14:53:17.714 voice_stream_start source=ble:system
14:53:17.804 voice_session_start owner=RemoteMic
14:53:17.806 atv_ctl hex=04000200            ← 遥控器开始推流
14:53:20.459 voice_finish owner=Some(RemoteMic) draining=false queued_ms=2414
14:53:20.461 voice_dispatch source=key_hid active=false target=Ble gate=true
14:53:20.462 atv_tx hex=0d00                 ← 松手真正关麦
14:53:20.474 atv_ctl hex=0000                ← 遥控器确认停流
14:53:23.034 voice_drain_end reason=elapsed → voice_stop → event_voice_end
```

60 秒上限也正确关麦了（14:54:39：`voice_dispatch source=tick active=false` → `atv_tx 0d00` → `ctl 0000`）。

唯一失败的是“语音键不应开麦”：14:53:38 按下语音键时日志是

```
14:53:38.270 atv_ctl hex=08
14:53:38.271 atv_tx hex=0c00        ← 仍然答应了 MIC_OPEN
14:53:38.367 voice_session_start
```

原因见第 8 节第 3 条（role 推断失败），已改为显式开关。

### 仍未验证

- 关闭「语音键自动开麦」后，UR02 收到 `08` 不回 `0c 00` 时的行为（是否重试/超时）；
  若它仍自行推流，`04 → 0d` 兜底会立即关掉，日志里会看到 `atv_ctl 04` 紧跟 `atv_tx 0d`。

## 10. 2026-12-19 追加修复：连接时开关被重置

现象：配置里 `hardware_voice_key=false`，日志里 `voice_key_policy hardware_voice_key=false`、
`voice_stream_cmd … hardware_voice_key=false`，但按语音键仍然立刻 `atv_tx 0c00` 开麦。

日志证据（14:11:24）：

```
06:11:24.089 atv_ctl hex=08
06:11:24.089 atv_tx hex=0c00          ← 没有对应的 voice_dispatch active=true
06:11:24.090 event_key hid:12:207 down=true
06:11:24.126 voice_stream_start
```

根因：`AtvLink::on_ready` 在遥控器连上时执行 `self.voice = AtvVoiceSession::new(...)`，
只恢复了 toggle 模式和 ADPCM nibble 顺序，**没有恢复 `hardware_voice_key_enabled`**。
启动时同步下去的 `false` 只作用在连接前的旧会话上，连接后新会话回到默认 `true`，
于是硬件 `08` 又被答成 `MIC_OPEN`。

修复：`on_ready` 重建会话后重新套用 `self.hardware_voice_key`
（`v1/crates/core/src/system_ble_voice.rs`），并新增回归测试
`hardware_voice_key_off_survives_ready_and_still_allows_host_open`：
连接后硬件按键不产生写命令，主机主动开麦仍发 `0c 00`。

## 11. 松手后延迟关闭（0–600 ms）

用途：说完话松手太快时，尾音可能还没推完就关流。语音设置新增「松手后延迟关闭」，
0 / 100 / 200 / 300 / 400 / 500 / 600 毫秒，默认 0（立即关闭）。

实现（`v1/crates/runtime/src/voice_session.rs`）：

- `VoiceConfig.close_delay_ms`（serde 默认 0，校验 ≤600），开始时写入会话。
- 松手时不再立即 `stop_session`：
  - 电脑麦克风 / USB 麦克风：挂 `close_at_ms = 松手时刻 + delay`，到点才停；
  - 遥控器麦克风：原有“排空队列”逻辑不变，另外记录 `close_at_ms`；`tick` 里
    必须 **排空结束且到达 close_at** 才真正关闭（两者取较晚），避免延迟反而截断排空。
- 防抖与连按：
  - 同一次松手的重复抬起不会重排定时（`close_at_ms` 已存在直接返回）；
  - 延迟期间再次按下：立即结束旧会话并发 MIC_CLOSE，然后按新按下开始新会话；
  - 延迟期间切 Toggle、取消、断开等路径都由 `stop_session` 清掉挂起定时。
- 新日志：`voice_close_delay`（挂起）与 `voice_close_delay_end`（到点或被打断）。

测试：

- `close_delay_keeps_take_open_then_stops_and_new_press_restarts_cleanly`：
  300 ms 延迟内保持录音、重复抬起不延长、到点关闭；延迟期间再按会先结束再重开。
- 遥控器麦克风路径沿用原有 `voice_drain_*` 测试（排空语义未被改变）。

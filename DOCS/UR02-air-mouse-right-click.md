# UR02 飞行鼠标模式：把任意键在鼠标模式下改成右键

## 需求

UR02 有个「模式切换键」切到飞行鼠标（挥动遥控器移动指针）。鼠标模式下按 OK 只会出鼠标左键，
不再发自定义的 Enter。希望把**菜单键或任意其它键**做成「只在飞行鼠标模式下 = 鼠标右键」，
普通模式仍执行原来的动作。

## 实测依据（2026-12-18，Raw Input 探针 `test/rawinput_probe.py`）

| 观察项 | 结果 |
|---|---|
| 按模式切换键（去、回） | **0 条报文**：鼠标 / 键盘 / 消费者 / 系统控制四个通道都没有，也没有厂商 HID 报告 |
| 飞行鼠标挥动 | 约 64 条/秒；轻动 0.4 秒也有 22 条（毫秒级出现） |
| 鼠标模式下静止 8.0 秒 | **0 条**（任意通道） |
| 鼠标模式下静止 8.8 秒 | **0 条**（任意通道） |
| 鼠标模式按 OK | 只有鼠标左键（buttons=0x1/0x2），**没有**消费者报文，所以不会同时出 Enter |
| 菜单键（两种模式） | 都发同一个消费者报文（`hid:12:64`） |
| App 自己注入的鼠标事件 | `hDevice = 0`（探针显示 `dev=?`），必须排除，否则右键会把自己的注入当成遥控器活动 |

结论：

- 模式切换键对电脑完全静默，**拿不到“模式状态”**。
- 飞行鼠标的移动/点击是可观测的，而且**一动就有**；静止时没有任何心跳。
- 因此采用「最近 500 ms 内收到过这台遥控器的鼠标报文」作为飞行鼠标模式判定（用户确认）。

## 实现

1. **采集**（`v1/crates/hal-windows/src/win_hid_live.rs`）
   - Raw Input 增加鼠标用法注册（Usage Page 0x01 / Usage 0x02）。
   - `WM_INPUT` 的 `RIM_TYPEMOUSE` 分支只接受这台遥控器（VID/PID 匹配）且 `hDevice != 0`
     （排除 SendInput 注入），记录时间戳。
   - 暴露 `remote_mouse_active(window_ms)`。
2. **平台接口**（`v1/crates/runtime/src/platform.rs`）
   - `PlatformBackend::remote_mouse_active(window_ms)`，默认 `false`；
     Windows 后端转调 Raw Input 的时间戳。
3. **每键动作**（`v1/crates/core/src/model.rs`）
   - `Button.mouse_action: Action`（`serde(default)`，仅允许鼠标左键/右键/中键）。
   - 普通动作、双击、长按保持不变。
4. **派发**（`v1/crates/runtime/src/engine.rs`）
   - 常量 `REMOTE_MOUSE_MODE_WINDOW_MS = 500`。
   - 按下时：该键有 `mouse_action`、不是语音键、且 `remote_mouse_active(500)` 为真 →
     本次按下锁定执行 `mouse_action`（忽略双击/长按），松手沿用同一锁定；
     否则完全按原动作执行。
   - 锁定集合 `mouse_mode_pressed` 保证按下/松手判定一致，不会因为中途模式变化而拆散。
5. **界面**（`v1/apps/desktop/src/components/Inspector.tsx`）
   - 选中按键后，检查器新增开关「飞行鼠标模式下按此键 = 鼠标右键」；
     打开写入 `mouse_action = {kind:"mouse", target:"right"}`，关闭写回 `none`。
   - 语音键不显示该开关。

## 行为边界（500 ms 窗口）

- 挥动/轻动 → 500 ms 内按该键 → 执行鼠标右键 ✅
- 移动指针后停顿超过 0.5 秒再按该键 → 执行原动作（因为没有“模式”信号，静止与普通模式无法区分）
- 从鼠标模式切回普通模式后 500 ms 内按该键 → 会出一次右键（切回按键本身不产生报文）

## 验证

- 单元测试：`cargo test -p remotehub-runtime mouse_mode`
  - 普通模式下按菜单键执行原动作；
  - 模拟「最近有鼠标报文」时按同一颗键，只产生 `mouse:Right:true/false`，不产生原动作。
- 真机验证日志（`bt-ur02.log` 以外的行为）：鼠标模式下按键应只出右键；普通模式应恢复原功能。

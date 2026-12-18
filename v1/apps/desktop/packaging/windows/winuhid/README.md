# WinUHid 驱动包（原版，勿自行编译）

这 4 个文件直接取自上游官方安装包 `10RemoteHub-1.1.3-win-x64-Setup.exe` 内的 `winuhid/` 目录，
是上游签名发布的原版二进制，**不要**用 `build_winuhid_driver.ps1` 或 WDK 重新编译，否则签名与
`.cat` 目录文件会失效。

用途：`build_setup_exe.ps1 -WinUHidDir <本目录>` 会把它们原样放进安装包的 `winuhid/`
（`WinUHidDriver.inf` / `WinUHidDriver.cat` / `WinUHidDriver.dll` / `WinUHidCertificate.cer`），
CI（`.github/workflows/build-windows-reusable.yml`）就是这样引用的。

SHA-256：

```
2b82fd9ab239b0a204ddaa00ca2b5e556be211414e829dbc72c64e2425c7a60b  WinUHidCertificate.cer
0978a0ac01dbc0cd59baf11f72e376ffac6adc61fd7fbf7271682edca40161eb  WinUHidDriver.cat
41eaa899f82a2e05c13841b977fa36f48904839ab89b622b35a3dc466b2093b3  WinUHidDriver.dll
0c13876c18a202007bb6d0190df816980c36e7f695bb886639a691a1b69c2178  WinUHidDriver.inf
```

WinUHid 本体为 MIT（Copyright (c) 2025 Cameron Gutman），署名见
`v1/apps/desktop/src-tauri/resources/NOTICE-winuhid.txt`。

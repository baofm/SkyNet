# SkyNet Trust & CA Helper (Magisk / KernelSU / APatch 模块)

本模块与 SkyNet 主应用内置的 LSPosed 模块协同工作，提供类似 **AlwaysTrustUserCerts + JustTrustMe** 的抓包辅助能力：

1. **Systemless 系统 CA 证书持久化挂载（Android 10 ~ 15+）**
   - 自动同步以下来源的 CA 证书到系统信任库：
     - 用户已安装的 CA 证书（`/data/misc/user/0/cacerts-added/`）
     - SkyNet 本地生成的根证书（`/data/local/tmp/skynet/ca/skynet_ca.crt`）
     - 手动放入 `/data/adb/modules/skynet_ca/certs/` 的自定义 `.0` / `.crt` / `.pem` 证书
   - **Android 10 ~ 13**：通过 Magisk/KernelSU Magic Mount 挂载至 `/system/etc/security/cacerts`。
   - **Android 14 ~ 15+**：自动挂载至 Conscrypt APEX（`/apex/com.android.conscrypt/cacerts`），并通过 `nsenter` 注入 `zygote` / `zygote64` 挂载命名空间，确保重启及新启动的应用均生效。
2. **LSPosed JustTrustMe 协同配置**
   - 自动初始化 `/data/local/tmp/skynet/xposed_config.properties`（权限 `0644`），供 SkyNet LSPosed 模块（`SkyNetHookEntry` + `SslUnpinningHooks`）按包名粒度控制：
     - `Conscrypt TrustManagerImpl` / `CertPinManager`
     - `NetworkSecurityTrustManager` (`network_security_config.xml`)
     - `SSLContext.init` / `HttpsURLConnection`
     - `OkHttp3` / `OkHttp4` (`CertificatePinner`, `check$okhttp`, `OkHttpClient.Builder`, `Proxy.NO_PROXY` 修正)
     - `OkHttp2` / `TrustKit` / `Apache HttpClient`
     - `WebViewClient.onReceivedSslError`

---

## 打包模块 Zip

### Windows (PowerShell)
```powershell
cd magisk-module
.\build.ps1
```

### Linux / macOS
```bash
cd magisk-module
chmod +x build.sh
./build.sh
```

生成的刷入包位于：`magisk-module/dist/skynet-trust-magisk.zip`

---

## 安装与使用

1. 在 **Magisk / KernelSU / APatch** 管理器中刷入 `skynet-trust-magisk.zip` 并重启手机。
2. 安装 SkyNet APK，并在 **LSPosed 管理器**中启用 **SkyNet** 模块，勾选需要抓包调试的目标应用（作用域）。
3. 若后续在系统设置中安装了新的用户证书或重新生成了 SkyNet CA，可免重启立即同步：
   ```bash
   adb shell "su -mm -c 'sh /data/adb/modules/skynet_ca/sync_now.sh'"
   ```
4. 查看模块运行日志：
   ```bash
   adb shell "cat /data/local/tmp/skynet/magisk_module.log"
   ```

## 配置说明 (`/data/local/tmp/skynet/xposed_config.properties`)

| 配置项 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `enabled` | `true` | LSPosed Hook 总开关 |
| `ssl_unpinning` | `true` | 启用 JustTrustMe SSL Pinning 放行 |
| `bypass_no_proxy` | `true` | 忽略 OkHttp `Proxy.NO_PROXY` |
| `webview_ssl_bypass` | `true` | 自动放行 WebView SSL 错误 |
| `log_verbose` | `false` | 输出详细 Hook 命中日志 |
| `mode` | `blacklist` | `blacklist`（按 LSPosed 作用域排除）或 `whitelist`（仅放行白名单） |
| `enabled_packages` | *(空)* | 白名单包名（逗号分隔） |
| `disabled_packages` | `com.skynet.capture` | 黑名单包名（逗号分隔） |

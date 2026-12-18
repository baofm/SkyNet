# SkyNet

<p align="center">
  <strong>Android 独立 Root 透明抓包与全链路网络调试工具（App + 桌面 Web + AI MCP）</strong>
</p>

<p align="center">
  <img alt="Platform" src="https://img.shields.io/badge/Android-10%20~%2015%2B-3DDC84?logo=android&logoColor=white" />
  <img alt="ABI" src="https://img.shields.io/badge/ABI-arm64--v8a-blue" />
  <img alt="Daemon" src="https://img.shields.io/badge/Daemon-Rust%20%2B%20Tokio%20%2B%20Rustls-orange?logo=rust&logoColor=white" />
  <img alt="UI" src="https://img.shields.io/badge/App-Kotlin%20%2B%20Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" />
  <img alt="MCP" src="https://img.shields.io/badge/AI-MCP%20Server%20(Node%2020%2B)-10B981" />
  <img alt="License" src="https://img.shields.io/badge/License-MIT-yellow.svg" />
</p>

**SkyNet** 是一款面向已 Root Android 设备的本地网络抓包与调试工具。核心抓包引擎采用 **Rust** 编写，通过 `iptables` / `ip6tables` 实现系统级透明代理，**不占用 Android VPN 槽位**；同时集成了 **LSPosed SSL Unpinning 模块（Java + Native BoringSSL）**、**Systemless CA 挂载模块**、**免安装局域网多机桌面 Web 控制台** 以及 **零依赖 MCP Server**，打通手机单机调试、电脑大屏分析与 AI Agent 协同排障。

---

## 核心特性

### 抓包引擎与网络兼容（Rust Daemon）
- **无 VPN 透明代理**：基于 IPv4/IPv6 `iptables` / `ip6tables` NAT `REDIRECT` 按 UID 精准分流（支持白名单 / 黑名单 / 全局模式），可与常规 VPN 共存；支持标准 80/443、自定义端口与全 TCP 端口模式，并提供 QUIC（UDP 443）阻断降级。
- **全协议解析**：支持 **HTTP/1.1**、**HTTP/2**、**HTTPS (TLS MITM)**、**WebSocket (WS/WSS)** 与 **SSE (`text/event-stream`)** 流式转发与抓包；自动解压 `gzip`、`deflate`、`br (Brotli)`、`zstd`。
- **真实开发环境适配**：
  - **上游代理链**：支持将抓包流量二次转发至 **HTTP CONNECT / SOCKS5** 上游代理（含可选账号密码鉴权）。
  - **自定义 Hosts 映射**：支持精确域名、通配符（`*.dev.local`）、IPv6 与端口覆盖，透明代理与重放统一生效。
  - **忽略上游自签名 TLS 证书**：一键兼容内网自签名测试服务端。
  - **自动放行与 Bypass**：支持通配符域名透传列表；客户端证书拒绝的域名会自动记录并放行后续连接，支持诊断页一键清除。

### 证书挂载与 SSL Pinning 绕过
- **独立根证书（Root CA）**：每台设备首次启动本地生成唯一私钥 CA，支持一键安装系统证书、重新生成与指纹自检。
- **Android 10 ~ 15+ Systemless 挂载**：配套 Magisk / KernelSU / APatch 模块，自动适配 Android 10–13 `/system/etc/security/cacerts` 与 Android 14–15+ Conscrypt APEX 证书目录（`nsenter` 注入 zygote 挂载命名空间）。
- **单 APK 集成 LSPosed 模块**：内置 Java 层（Conscrypt、NetworkSecurityTrustManager、OkHttp2/3/4、Cronet/TTNet、WebViewClient、TrustKit 等）与 Native 层（BoringSSL / OpenSSL PLT/GOT）调试辅助，支持按包名配置开关与 `Proxy.NO_PROXY` 修正。

### 深度解析、主动调试与会话持久化
- **表达式过滤引擎（`FlowFilterEngine`）**：完整支持 mitmproxy / Charles 风格过滤表达式（`~m`、`~c`、`~d`、`~u`、`!~a`、`~b`/`~bq`/`~bs`、`~h`/`~hq`/`~hs`、`~dur`、`~size`、`~app`、`~rw`、`~marked`、`~comment`、逻辑运算 `&` `|` `!` `()`），支持自定义过滤预设。
- **Protobuf / gRPC & 编码 JSON 预览**：无 Schema 按字段编号解析，并支持导入 `.proto` / `.zip` 还原完整字段名与 gRPC 方法类型；自动展开 URL 编码或嵌套字符串中的 JSON；内置图片与 Hex 预览。
- **主动调试闭环**：支持 **Rewrite / Map Local / Map Remote**（增删请求/响应头、Mock 响应、正文替换、延迟注入）、**实时断点（Request / Response / Both）**、以及 **请求编辑重放（Replay）**。
- **历史会话归档与 HAR 1.2 导入/导出**：支持将当前流量 gzip 压缩归档到本地磁盘（保存/加载/重命名/删除），支持导入外部 `.har` 文件回放分析，并支持脱敏导出标准 HAR 1.2。
- **移动端快捷体验**：内置悬浮窗实时流监控、下拉通知栏控制、Android 快捷设置磁贴（Quick Settings Tile）与一键防断网应急网络重置。

### 局域网桌面 Web 控制台（零客户端依赖）
- 网页资源直接打包在 APK 内，手机开启后电脑浏览器访问 `http://<手机IP>:18082` + 6 位随机配对码即可使用（暗色 / 亮色双主题，无外部 CDN 依赖）。
- **多台手机协同抓包**：同时配对多台手机，提供「全部设备（聚合）」时间线视图、分设备颜色标识、批量启停、规则跨设备同步推送、多机合并导出 HAR。
- **三端能力打通**：应用管理页显示手机真实 App Logo；详情页直接复用手机端 Protobuf / gRPC / 编码 JSON 解码预览；支持星标备注同步、上游代理/Hosts 配置热更新、CA/LSPosed 诊断面板、历史会话归档与导入 HAR。

### AI Agent 接入（零依赖 MCP Server）
- 仓库 `mcp/` 提供基于 Node.js（`>= 20`）的零依赖 `stdio` MCP 桥接服务，可直接接入 **Claude Code、Cursor、Antigravity、VS Code、Codex CLI、Claude Desktop** 等 AI 工具。
- 支持多机聚合查询、流量概览、表达式检索、分段/`json_path`/`body_grep` 下钻、跨设备流量结构化 Diff、CA/LSPosed 诊断、会话归档与 HAR 导入导出；**默认只读 + 全链路敏感凭据脱敏**，写操作与重放通过 `--enable-write` / `--enable-replay` 显式门控。

---

## 系统架构

```mermaid
flowchart LR
    subgraph PC["PC / AI 客户端（可选）"]
        Web["桌面浏览器\n(多机聚合 Web 控制台)"]
        AI["AI Agent\n(Claude Code / Cursor / Antigravity ...)"]
        MCP["skynet-mcp\n(Node.js stdio Bridge)"]
        AI <-->|"MCP JSON-RPC 2.0"| MCP
    end

    subgraph Phone["Android 设备 (Root + 可选 LSPosed)"]
        App["SkyNet Android App\n(Kotlin + Jetpack Compose)"]
        GW["RemoteWebService\n(0.0.0.0:18082 · 6位配对码 + Bearer)"]
        Daemon["skynet-daemon (Rust)\nProxy :18080 · API 127.0.0.1:18081"]
        Disk["本地持久化\n(CA / Rules / Sessions.json.gz)"]
        Net["iptables / ip6tables\n(按 UID 透明重定向 + QUIC 阻断)"]
        Hook["Magisk CA 模块 +\nLSPosed SSL Hook"]

        App <-->|"Loopback HTTP API"| Daemon
        GW <-->|"Loopback + 状态同步"| Daemon
        Daemon <--> Disk
        Daemon <--> Net
        Hook -.->|"系统信任 CA + 放行 Pinning"| Net
    end

    Web <-->|"LAN HTTP /remote-api/v1"| GW
    MCP <-->|"LAN / adb forward"| GW
```

> 安全边界：Rust daemon 的控制 API 始终严格绑定在 `127.0.0.1:18081`，仅在用户主动开启「桌面 Web 控制台」时由 `RemoteWebService` 在 `18082` 端口提供带随机配对码与会话令牌鉴权的局域网网关。

---

## 环境要求

| 组件 | 要求 |
| :--- | :--- |
| **Android 系统** | Android 10 (API 29) ~ Android 15+（`arm64-v8a`） |
| **Root 框架** | Magisk v24+ / KernelSU / APatch |
| **Hook 框架（可选）** | LSPosed（用于绕过应用层与 Native SSL Pinning） |
| **PC 端 MCP（可选）** | Node.js `>= 20.0.0`（零 `npm` 依赖） |

---

## 快速开始

### 1. 安装应用与系统证书模块

1. 安装 SkyNet APK（从 Releases 下载或按下方步骤自行编译）。
2. （推荐）在 Magisk / KernelSU / APatch 中刷入 `magisk-module/dist/skynet-trust-magisk.zip` 并重启，实现 Android 10–15+ 系统证书持久化挂载。
3. （可选）在 **LSPosed 管理器** 中启用 **SkyNet** 模块，并勾选需要抓包的目标应用作用域。

### 2. 开始手机端抓包

1. 打开 SkyNet，授予 Root 权限，在 **工具 → 核心运行** 启动 Daemon。
2. 在 **工具 → 代理与证书** 点击 **安装系统证书**，确认「系统 CA」状态绿灯就绪。
3. 在 **应用** 页勾选目标应用（推荐白名单模式），回到 **抓包** 页点击开始抓包即可。

### 3. 开启局域网桌面 Web（可选）

1. 进入 **工具 → 核心运行 → 桌面 Web 控制台**，点击开启。
2. 在电脑浏览器访问手机显示的 `http://<手机IP>:18082`，输入 6 位配对码即可使用。
3. 如处于隔离 Wi-Fi，可通过 USB 执行 `adb forward tcp:18082 tcp:18082` 后访问 `http://127.0.0.1:18082`。
4. 详细用法与多机聚合抓包说明参见 [docs/REMOTE_WEB.md](docs/REMOTE_WEB.md)。

### 4. 接入 AI Agent（MCP，可选）

在你的 AI 客户端 MCP 配置中加入（将路径替换为本仓库实际路径）：

```json
{
  "mcpServers": {
    "skynet": {
      "command": "node",
      "args": ["<path-to-SkyNet>/mcp/src/index.mjs"]
    }
  }
}
```

然后在对话中直接让 AI 配对手机（提供 IP 与 6 位配对码）即可开始排查接口。完整配置（Antigravity / Claude Code / Cursor / VS Code / Codex / Claude Desktop）、权限档位与工具清单参见 [docs/MCP.md](docs/MCP.md)。

---

## 从源码构建

### 环境依赖
- **JDK 17+** & **Android SDK (API 35)** & **Android NDK `27.1.12297006`**
- **Rust 工具链**（`rustup target add aarch64-linux-android`）
- **Node.js `>= 20`**（运行 MCP 服务与测试）

### 1. 编译 Rust Daemon（`arm64-v8a`）

配置 `daemon/.cargo/config.toml` 指向本机 NDK `aarch64-linux-android30-clang` 链接器，然后执行：

```bash
cd daemon
cargo test
cargo build --release --target aarch64-linux-android
cp target/aarch64-linux-android/release/skynet-daemon ../android/app/src/main/jniLibs/arm64-v8a/libskynet_daemon.so
```

### 2. 编译与安装 Android APK

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
# 安装到已连接的 ADB 设备
./gradlew installDebug
```

### 3. 打包 Magisk / KernelSU 模块（可选）

```bash
# Linux / macOS
cd magisk-module && ./build.sh

# Windows PowerShell
cd magisk-module && .\build.ps1
```

产物位于 `magisk-module/dist/skynet-trust-magisk.zip`。

### 4. 测试 MCP Server

```bash
npm test --prefix mcp
```

---

## 项目结构

```text
SkyNet/
├── android/                  # Android 客户端（Kotlin + Jetpack Compose + Native SSL Hook + 内嵌桌面 Web）
│   └── app/src/main/
│       ├── assets/remote-web/  # 零依赖局域网桌面 Web 控制台 (HTML/CSS/ES Module)
│       ├── cpp/                # Native BoringSSL / OpenSSL PLT/GOT Hook (CMake)
│       ├── java/com/skynet/capture/
│       │   ├── core/           # 过滤引擎、Protobuf/gRPC 解码、BodyFormatter、标注、Daemon 控制
│       │   ├── data/           # Daemon API 客户端、模型、偏好配置
│       │   ├── service/        # 前台服务、悬浮窗、快捷磁贴、RemoteWebService 网关
│       │   ├── ui/             # Compose 界面与 MainViewModel
│       │   └── xposed/         # LSPosed 模块入口与 Java/Native SSL Unpinning
│       └── jniLibs/arm64-v8a/  # 随 APK 打包的 Rust daemon 二进制 (libskynet_daemon.so)
├── daemon/                   # Rust 透明代理与调试引擎 (Tokio + Hyper + Rustls + Axum)
│   └── src/                    # proxy / upstream / api / store / sessions / rules / breakpoint / ca / iptables
├── magisk-module/            # Magisk / KernelSU / APatch Systemless CA 挂载模块
├── mcp/                      # 零依赖 Node.js MCP stdio Server 与 E2E 测试
└── docs/                     # 专题文档
```

---

## 文档索引

- [桌面 Web 控制台与多机协同指南](docs/REMOTE_WEB.md)
- [MCP Server 接入与使用指南（适配主流 AI Agent）](docs/MCP.md)
- [Protobuf / gRPC 参数名预览说明](docs/PROTOBUF_PREVIEW.md)
- [Daemon 本地 IPC API 契约](docs/API_CONTRACT.md)
- [Magisk / KernelSU CA 挂载模块说明](magisk-module/README.md)
- [产品需求与架构设计文档 (PRD/FRD)](REQUIREMENTS.md)

---

## 免责声明与合规说明

本项目仅面向 **合法的应用开发调试、接口联调、性能分析与经授权的安全测试**。  
请勿在未经明确授权的设备、系统或第三方服务上使用本工具的 HTTPS 解密、证书绕过或流量篡改能力。因滥用本项目产生的任何后果与法律责任均由使用者自行承担。

---

## 贡献与开源协议

欢迎提交 Issue 或 Pull Request 共同完善 SkyNet。  
本项目基于 [MIT License](LICENSE) 开源。

# SkyNet —— Android 单机独立抓包与网络调试工具功能需求文档 (PRD/FRD)

> **文档版本**：v1.0  
> **目标平台**：Android 10 ~ Android 15+（已 Root 且已安装 LSPosed 框架）  
> **核心定位**：不依赖 PC 端，完全在 Android 设备本地完成网络抓包、协议解析、HTTPS 解密、请求篡改与重放的全链路网络调试工具。

---

## 1. 项目背景与产品目标

### 1.1 背景与痛点
在移动端开发、QA 测试及网络协议分析过程中，传统抓包方式存在以下明显痛点：
1. **依赖电脑端**：使用 Charles、Fiddler、mitmproxy 等工具需要手机与 PC 处于同一局域网并配置代理，脱离电脑环境无法使用。
2. **传统单机 VPN 抓包的局限**：基于 Android `VpnService` 的抓包应用会占用系统唯一 VPN 槽位（无法与其他代理/VPN 工具共存），且容易被目标应用检测到 VPN 接口状态。
3. **高版本 Android 证书与安全策略限制**：Android 7+ 默认不信任用户级 CA 证书；Android 14+ 将系统证书迁移至 APEX（`com.android.conscrypt`），传统写入 `/system` 的方式失效。
4. **应用层网络行为难以观测**：部分应用强制忽略系统代理（`Proxy.NO_PROXY`）、启用证书固定（SSL Pinning）或使用 QUIC/自定义协议，导致常规代理层抓包失败或无法定位发包代码。

### 1.2 产品目标
依托设备已有的 **Root 权限** 与 **LSPosed 框架**，打造一款**架构清晰、稳定防断网、操作符合手机端交互习惯**的独立抓包应用，通过「主应用 + Root 守护模块 + LSPosed 协同模块」三位一体架构实现：
- **不占 VPN 槽位**的系统级透明抓包，支持与常规 VPN/代理共存。
- **开箱即用**的系统证书自动挂载（兼容 Android 10 ~ 15+）。
- **按应用粒度可控**的 LSPosed 诊断辅助，提升 HTTPS 调试可见性与代码定位效率。
- **手机端闭环调试**：支持实时过滤、结构化预览、断点修改、本地 Mock、请求重放与标准格式导出。

---

## 2. 系统总体架构与模块协同设计

系统采用**单 APK 集成 LSPosed 模块 + 配套 Root 守护进程/Systemless 模块**的混合架构，兼顾部署便捷性与底层性能。

```mermaid
flowchart TD
    subgraph UI["主应用层 (Kotlin + Jetpack Compose)"]
        A1["实时抓包流 & 详情解析"]
        A2["过滤 / 重写 / 断点 / Mock 规则管理"]
        A3["悬浮窗 & 快捷磁贴控制"]
        A4["证书与模块状态管理中心"]
    end

    subgraph Engine["本地核心抓包引擎 (Root Native Daemon)"]
        E1["透明代理 & MITM 引擎 (HTTP/1.1, H2, WS, TLS)"]
        E2["流量解析与流式落盘 (SQLite + 分片存储)"]
        E3["规则匹配引擎 (Rewrite / Breakpoint / Throttle)"]
        E4["Watchdog 异常保护 (防断网自动回滚)"]
    end

    subgraph RootMod["Root 辅助层 (Magisk / KernelSU / APatch)"]
        R1["iptables / nftables 流量重定向 (TPROXY / REDIRECT)"]
        R2["Systemless CA 证书挂载 (适配 Android 14+ APEX)"]
        R3["Socket UID/PID 归属查询 (/proc/net & Netlink)"]
    end

    subgraph LSPMod["LSPosed 协同模块 (按需注入目标 App)"]
        L1["代理策略修正 (处理 NO_PROXY)"]
        L2["TLS 调试辅助 (按包名启用证书校验放行)"]
        L3["应用层直采 (OkHttp / HttpURLConnection / WebView)"]
        L4["发包调用栈采集 (Stack Trace)"]
    end

    UI <-->|"本地 Unix Domain Socket / gRPC"| Engine
    Engine <-->|"Root 权限调用"| RootMod
    UI -.->|"跨进程配置同步 (按包名策略)"| LSPMod
    LSPMod -->|"上报明文流量 / 调用栈 (本地 IPC)"| Engine
```

### 2.1 运行环境要求
| 项目 | 最低要求 | 推荐配置 |
| :--- | :--- | :--- |
| 操作系统 | Android 10 (API 29) | Android 12 ~ 15+ |
| Root 方案 | Magisk v24+ / KernelSU / APatch | KernelSU / Magisk 最新稳定版 |
| Hook 框架 | LSPosed (Zygisk) | LSPosed 最新维护分支 |
| CPU 架构 | ARM64-v8a | ARM64-v8a |

---

## 3. 核心功能需求明细

### 3.1 流量捕获引擎（多模式支持）
系统需提供多种捕获引擎模式，用户可根据场景在设置中一键切换：

| 捕获模式 | 实现原理 | 核心优势 | 适用场景 |
| :--- | :--- | :--- | :--- |
| **Root 透明代理模式（默认推荐）** | 通过 `iptables`/`nftables` 将目标 UID 的 TCP/UDP 流量重定向至本地代理守护进程端口 | 不占用 VPN 槽位，可与现有 VPN 共存；无需配置系统 Wi-Fi 代理 | 日常绝大多数 HTTP/HTTPS/WS/TCP 抓包 |
| **LSPosed 应用层直采模式** | 在目标 App 进程内 Hook 主流网络框架（OkHttp 等），直接捕获请求与响应对象并上报 | 无需配置代理或处理底层 TLS 握手；可同时获取发包调用栈 | 强制直连、使用非标准 TLS 库或需定位代码的场景 |
| **VPNService 兜底模式** | 基于 Android `VpnService` + `tun2socks` 接管流量 | 无需修改系统路由表，排障隔离性好 | 排查透明代理兼容性问题时降级使用 |
| **原始链路层抓包模式** | 集成 `tcpdump` / `libpcap` 抓取网卡原始数据包 | 完整保留底层 TCP 握手、重传、ICMP、DNS 等信息 | 排查底层网络故障，导出 `.pcapng` 深度分析 |

#### 协议解析支持清单
- **应用层**：HTTP/1.0、HTTP/1.1、HTTP/2（支持 HPACK 解码与多路复用流重组）、WebSocket (WS/WSS)、SSE (Server-Sent Events)。
- **传输层与网络层**：TCP 原始字节流、UDP 数据包、DNS（UDP/TCP/DoT/DoH 解析展示）。
- **HTTP/3 (QUIC) 处理策略**：提供「自动阻断 UDP 443 端口促使客户端降级为 HTTP/2」的可选开关，确保基于 QUIC 的现代应用可被完整解密分析。

---

### 3.2 分应用与精准流量过滤
1. **捕获范围控制（采集前过滤）**：
   - 支持**全局模式**、**应用白名单模式**（仅抓取选中应用，推荐）、**应用黑名单模式**（排除指定应用）。
   - 支持按系统应用 / 用户应用 / 工作资料（Work Profile）/ 多开分身应用分类检索与勾选。
   - **进程与 UID 精确归属**：在透明代理模式下，通过 `SO_ORIGINAL_DST` 与内核 Socket 表（`/proc/net/tcp6`、Netlink `SOCK_DIAG`）精准反查每条连接对应的 UID、PID 及包名，避免将流量错误归类为 `Unknown`。
2. **列表展示与离线检索（采集后过滤）**：
   - 快捷筛选标签：按应用图标、协议（HTTP/HTTPS/WS/TCP）、Method（GET/POST/PUT/DELETE）、状态码分段（2xx/3xx/4xx/5xx/Error）、媒体类型（JSON/HTML/Image/Media/Binary）。
   - 高级组合检索：支持对 URL、Host、Request Header、Request Body、Response Header、Response Body 进行关键词或正则表达式检索。
   - 支持保存常用过滤条件为「快捷视图（Preset）」。

---

### 3.3 证书管理与 HTTPS 透明解密
1. **CA 证书生命周期管理**：
   - 首次启动自动在本地生成独立的 2048-bit RSA / ECDSA 根证书（Root CA），确保每台设备私钥唯一，杜绝预置公共私钥带来的安全隐患。
   - 支持自定义证书有效期、重新生成、导出（`.pem` / `.crt` / `.0` 系统哈希格式）及导入用户自有 CA。
2. **系统级证书一键挂载（Root 能力）**：
   - **Android 10 ~ 13**：自动通过 Magisk/KernelSU 模块机制将证书挂载至 `/system/etc/security/cacerts/`，不破坏系统分区完整性（Systemless）。
   - **Android 14+**：自动适配 Conscrypt APEX 证书目录（`/apex/com.android.conscrypt/cacerts`），通过挂载命名空间（mount namespace）与 tmpfs overlay 实现系统证书持久化生效。
   - 提供「证书状态自检」面板，实时显示：用户证书状态、系统证书挂载状态、自环回 HTTPS 握手测试结果。
3. **SSL/TLS 透传列表（Bypass / Pass-through）**：
   - 支持按域名（含通配符如 `*.example.com`）或按应用配置「仅透传不解密」。
   - 内置敏感金融/支付类域名默认透传建议模板，用户可自由增删，减少对无关高敏业务的干扰。

---

### 3.4 LSPosed 协同模块功能需求
为实现「单 APK 安装、即装即用」，LSPosed 模块直接集成于主应用 APK 中，并通过精细化配置实现**按包名独立生效**。

1. **模块激活与状态感知**：
   - 主应用内置「LSPosed 协同中心」，实时检测：LSPosed 框架是否运行、本模块是否已启用、当前目标应用是否已加入 LSPosed 作用域。
   - 提供快捷跳转按钮直达 LSPosed 管理器的作用域配置页（若系统支持）。
2. **按应用粒度的诊断开关矩阵**：
   每个目标应用可独立配置以下能力，互不干扰：
   - **TLS 证书校验调试辅助**：针对开发者自有或授权测试的应用，兼容主流网络栈（Java `X509TrustManager`、`HostnameVerifier`、`OkHttp CertificatePinner`、`WebViewClient.onReceivedSslError`、`Cronet` 等），解决调试期因 SSL Pinning 导致无法抓包的问题。
   - **代理策略修正**：拦截并修正应用内强制指定 `Proxy.NO_PROXY` 的行为，确保流量正确进入抓包引擎。
   - **应用层网络库直采**：Hook `OkHttp` 拦截器链、`HttpURLConnection` 等，直接提取明文请求/响应并回传至主应用，作为透明代理的补充。
   - **发包调用栈（Call Stack）追踪**：在发起网络请求时记录精简后的 Java/Kotlin 调用栈，在抓包详情页中直接展示「是哪个类的哪一行代码发起了该请求」。
   - **WebView 调试开关**：可选开启目标应用的 `WebView.setWebContentsDebuggingEnabled(true)`，辅助 H5/Hybrid 页面排查。
3. **跨进程配置同步机制**：
   - 避免直接使用已废弃或不稳定的全局可读文件，优先采用本地 Socket（Unix Domain Socket）或基于内容提供者/受控共享存储的轻量 IPC，确保主应用修改开关后，目标进程无需重启或仅需重启目标 App 即可生效。

---

### 3.5 抓包数据可视化与深度解析
1. **实时请求列表页**：
   - 每条记录展示：应用图标、Method、状态码（色彩区分）、Host + Path、协议标识、耗时（ms）、响应体大小、发起时间、特殊标记（已被断点拦截 / 已被 Rewrite / 含调用栈）。
   - 支持「自动滚动到最新」开关与一键「暂停刷新 UI（后台继续捕获）」。
2. **请求与响应详情页（多 Tab 结构）**：
   - **总览（Overview）**：完整 URL、客户端/服务端 IP 与端口、TLS 版本与加密套件、重定向链、**耗时瀑布图**（DNS 解析 → TCP 建连 → TLS 握手 → 首字节 TTFB → 内容传输）。
   - **请求头 / 响应头（Headers）**：支持结构化键值对视图（可一键复制单条或全部）、Query 参数自动解码、Cookie 结构化解析、Raw 原始报文视图。
   - **请求体 / 响应体（Body）**：
     - **自动解压**：透明支持 `gzip`、`deflate`、`br (Brotli)`、`zstd` 编码。
     - **格式化与预览**：
       - `JSON`：语法高亮、树形折叠/展开、一键格式化、支持 JSONPath 查询。
       - `XML / HTML / CSS / JS`：代码高亮与自动缩进。
       - `Form-Data / Multipart`：表单字段与上传文件分离展示。
       - `Protobuf`：支持无 Schema 的 Wire Type 原始结构解析，并支持用户导入 `.proto` 文件进行语义化解码。
       - `多媒体`：直接渲染 PNG/JPEG/WebP/GIF/SVG 图片，支持音频/视频在线预览。
       - `Hex / Raw`：任意二进制数据的十六进制 + ASCII 对照视图。
   - **WebSocket / SSE 视图**：按时间线独立展示每条上行（↑）与下行（↓）消息帧、Opcode、负载大小与格式化内容。
   - **调用栈（Stack Trace）**：当启用 LSPosed 协同追踪时，展示过滤掉系统框架噪音后的业务调用栈。

---

### 3.6 主动调试与流量干预（无 PC 闭环能力）
1. **请求重放与编辑重发（Replay / Compose）**：
   - 任意历史请求支持「一键重放」或「编辑后重发」（修改 URL、Method、Headers、Body）。
   - 支持「独立构造请求（API 调试器）」，类似精简版 Postman。
   - 支持「批量循环重放（Repeat）」，可设置并发数、总次数与间隔，用于简单接口稳定性测试。
2. **实时断点调试（Breakpoint）**：
   - 支持配置断点规则（按应用、Host、URL 路径、Method 匹配），分别指定拦截「请求阶段（Request）」或「响应阶段（Response）」。
   - 命中断点时，通过悬浮窗或通知栏即时提醒用户；用户可在手机端直接修改 Header/Body/状态码后点击「放行（Continue）」或「丢弃/中止（Abort）」。
   - 支持配置断点超时时间（如 60 秒无操作自动放行），避免目标应用长期卡死。
3. **规则重写与 Mock（Rewrite / Map Local / Map Remote）**：
   - **Rewrite**：支持对命中请求的 Header、Query、Body 进行增加、删除、固定值替换或正则替换。
   - **Map Local**：将指定接口的响应直接替换为手机本地的 JSON/文本/静态文件，方便前端/客户端离线 Mock 联调。
   - **Map Remote**：将发往生产/测试 A 环境的请求透明重定向至测试 B 环境的域名或端口。
4. **弱网模拟与故障注入（Throttle & Fault Injection）**：
   - 支持按应用或全局模拟限速（如 2G / 3G / 弱 Wi-Fi / 自定义上下行带宽 KB/s）。
   - 支持注入固定或随机网络延迟（Latency）、模拟超时或直接返回指定 HTTP 错误码（如 500/502/504）。
5. **轻量级脚本扩展（V2.0 进阶）**：
   - 嵌入轻量级脚本引擎（如 QuickJS），允许开发者编写简短 JS 脚本处理自定义加解密（如业务层 AES/RSA/自定义签名）的预览与修改。

---

### 3.7 移动端专属交互体验（单机核心竞争力）
1. **悬浮窗（Floating Window）**：
   - **迷你悬浮球**：吸附屏幕边缘，实时显示抓包状态（录制中/暂停）与已捕获条数；单击展开，长按快捷启停。
   - **紧凑悬浮列表**：可在被测 App 界面上方半透明浮层中直接查看最新请求、点击查看简略 JSON、一键清空列表或打上「书签（Bookmark）」标记，无需频繁来回切换应用。
2. **快捷控制入口**：
   - 下拉通知栏常驻控制卡片（显示当前捕获模式、请求数、流量统计，提供「暂停/继续」「清空」「停止」按钮）。
   - Android 系统快捷设置磁贴（Quick Settings Tile），支持下拉一键启停抓包。
3. **代码与片段一键导出**：
   - 在详情页支持一键复制为：`cURL` 命令、`HTTPie`、`Python (requests)`、`OkHttp (Kotlin)` 片段，方便直接分享给后端或归档至工单。

---

### 3.8 会话管理与数据导入导出
1. **会话管理（Session）**：
   - 每次启停抓包可自动归档为一个独立会话，支持重命名、添加备注、按时间/应用检索历史会话。
   - 支持单条请求的「收藏 / 书签」与分组管理。
2. **多格式导入与导出**：
   - 导出为标准 **HAR 1.2**（可直接导入 Chrome DevTools / Charles / Reqable）。
   - 导出为 **PCAP / PCAPNG**（在原始抓包或兼容模式下，可直接用 Wireshark 打开）。
   - 导出单条或多条记录为 **Markdown / JSON 调试报告**。
   - 支持导入外部 `.har` 文件在手机端离线浏览分析。
3. **局域网临时共享（可选）**：
   - 一键在手机端开启临时局域网 HTTP 下载服务，生成短链接与二维码，方便团队成员在同局域网内直接下载导出的 HAR/PCAP 文件。

---

## 4. 配套辅助模块详细规划

### 4.1 Root 辅助模块（Magisk / KernelSU / APatch 模块）
建议提供可在主应用内一键安装/更新的配套 Root 模块（或由主应用通过 Root 权限动态部署守护进程）：
- **开机证书挂载脚本 (`post-fs-data.sh` / `service.sh`)**：
  - 自动检测 Android 版本，将主应用生成的 CA 证书挂载至系统信任目录（含 Android 14+ Conscrypt APEX 适配）。
- **核心代理守护进程 (`skynet-daemon`)**：
  - 使用 Rust 或 Go 编译为独立的 ARM64 原生二进制文件，以 Root 权限常驻后台（仅在抓包开启时激活或低功耗待命），负责高性能流量转发、TLS 终止、规则执行与数据落盘。
- **路由规则管理器与防断网看门狗（Watchdog）**：
  - 独立管理专属的 `iptables`/`nftables` 自定义链（如 `SKYNET_OUTPUT`），绝不污染系统默认规则。
  - **关键安全机制**：守护进程与主应用建立心跳检测；一旦主应用异常崩溃、守护进程退出或收到 SIGTERM，立即执行清理脚本卸载 `SKYNET_OUTPUT` 规则，彻底杜绝手机断网风险。

### 4.2 LSPosed 协同模块（集成于主 APK）
- **低侵入原则**：仅对用户在 LSPosed 管理器中明确勾选的目标 App 生效；未勾选的应用零 Hook、零性能损耗。
- **模块化 Hook 引擎**：将证书调试辅助、代理修正、OkHttp 直采、调用栈采集拆分为独立的 Hook 插件单元，单点异常（如目标 App 混淆或版本升级导致某个 Hook 失败）自动捕获异常并降级，绝不导致目标 App 闪退（Crash-safe）。
- **兼容性日志**：在主应用内提供 LSPosed 模块运行日志视图，方便开发者排查 Hook 命中情况。

---

## 5. 非功能性需求与安全合规边界

### 5.1 性能与资源控制
- **内存控制**：抓包响应体超过设定阈值（默认如 `1MB`）时，自动采用流式落盘至临时文件，列表页仅加载元数据索引，防止抓取视频/大文件下载时触发 OOM。
- **存储管理**：支持配置单条 Body 最大保存大小（如 1MB / 5MB / 10MB / 不限）与总缓存空间上限（默认 500MB，超出按 LRU 自动清理旧会话）。
- **转发吞吐**：透明代理引擎在常规 Wi-Fi / 5G 环境下，HTTP/HTTPS 转发延迟增加控制在 `< 10ms` 以内。

### 5.2 稳定性与防断网保障
- **优雅降级**：若 `nftables` 不可用自动回退至 `iptables-legacy` / `iptables-nft`；若透明代理启动失败，提示用户一键切换至 VPNService 兜底模式。
- **紧急恢复开关**：在应用设置与快捷磁贴中提供「紧急重置网络规则」按钮，一键清空所有本应用创建的路由规则。

### 5.3 安全性、隐私与合规边界
1. **数据完全本地化**：所有抓包流量、证书私钥、规则配置均存储在设备本地私有目录，**严禁**将抓包内容静默上传至任何远程服务器。
2. **显式状态提示**：抓包引擎或 MITM 代理运行期间，系统通知栏必须常驻不可静默隐藏的运行提示，确保设备所有者时刻知晓流量正在被监控。
3. **隐私脱敏导出**：导出 HAR 或分享调试报告时，提供「一键脱敏」选项，自动遮罩 `Authorization`、`Cookie`、`Set-Cookie`、`Token`、`Password` 等敏感字段值。
4. **合规使用声明**：首次启动需展示明确的授权与合规说明，限定本工具仅用于设备所有者的自有应用开发调试、QA 测试及经合法授权的网络安全分析。

---

## 6. 技术栈选型建议

| 模块 | 推荐技术栈 | 选型理由 |
| :--- | :--- | :--- |
| **Android 主应用 UI** | Kotlin + Jetpack Compose + Material 3 | 声明式 UI 开发效率高，列表/暗黑模式/悬浮窗适配流畅 |
| **本地抓包与代理引擎** | **Rust** (Tokio + Hyper + Rustls/BoringSSL) 或 **Go** (net/http + gVisor) | 内存安全、高并发低开销、单静态二进制文件易于随 APK 打包并通过 Root 启动 |
| **本地数据存储** | SQLite (元数据与检索索引) + 独立二进制文件 (Body 载荷) | 避免大 Blob 撑爆数据库，兼顾全文检索速度与大文件读写性能 |
| **LSPosed 模块开发** | Kotlin + YukiHookAPI / 原生 Xposed API | 封装完善、支持热感知与安全异常捕获，易于维护多版本 Android 兼容 |
| **进程间通信 (IPC)** | Unix Domain Socket (Protobuf / JSON-RPC) | 跨 Root 守护进程、主应用及 LSPosed 目标进程通信高效且不依赖外部端口 |

---

## 7. 分阶段迭代路线图 (Roadmap)

### Phase 1：MVP 核心闭环（v1.0）
- [ ] 完成基础架构：主应用 UI 框架 + Root 守护进程通信链路 + Watchdog 防断网保护。
- [ ] 实现 **Root 透明代理模式**（`iptables` REDIRECT）与按应用（UID）白名单捕获。
- [ ] 实现本地 CA 生成与 **系统证书一键挂载**（支持 Android 10 ~ 15+）。
- [ ] 支持 HTTP/1.1、HTTPS、HTTP/2 抓包与详情页解析（Headers、JSON/Text/Image/Hex 预览、自动解压）。
- [ ] 基础关键词过滤、搜索、一键复制 cURL 与导出 HAR。

### Phase 2：LSPosed 协同与主动调试（v1.5）
- [ ] 集成 **LSPosed 协同模块**（单 APK），实现按应用粒度的代理修正、TLS 调试辅助与调用栈追踪。
- [ ] 上线 **悬浮窗（悬浮球 + 紧凑实时流）** 与系统快捷磁贴。
- [ ] 实现 **请求重放 / 编辑重发**、**Rewrite 重写规则**、**Map Local / Map Remote** 与 **断点调试**。
- [ ] 支持 WebSocket / SSE 帧解析与 HTTP/3 (QUIC) 自动降级开关。

### Phase 3：高级分析与扩展生态（v2.0）
- [ ] 支持 **LSPosed 应用层直采模式** 与 **PCAP/PCAPNG 原始抓包导出**。
- [ ] 支持 Protobuf（含 `.proto` 导入）解码与耗时瀑布图精细分析。
- [ ] 引入弱网模拟（限速/延迟/故障注入）与轻量级 JS 脚本插件引擎（自定义加解密预览）。
- [ ] 支持会话归档管理、脱敏导出与局域网扫码共享。

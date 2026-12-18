# SkyNet MCP 接入与使用指南

SkyNet 提供了一套**零依赖**的本地 MCP（Model Context Protocol）`stdio` 桥接服务（位于 [`mcp/src/index.mjs`](../mcp/src/index.mjs)），通过手机端「桌面 Web 控制台」的 `/remote-api/v1` 网关，把抓包查询、多设备对比、请求重放、重写/断点调试等能力接入各类 AI Agent / Coding 工具。

```text
AI Agent (Claude Code / Cursor / Antigravity / VS Code / Codex ...)
    │  MCP (stdio JSON-RPC 2.0)
    ▼
PC 端 skynet-mcp (node mcp/src/index.mjs)   ── 本地配置 ~/.skynet/mcp-devices.json
    │  HTTP + Bearer Token（局域网或 USB adb forward）
    ▼
手机端 RemoteWebService (0.0.0.0:18082)     ── 复用 FlowFilterEngine / 应用名解析 / App 状态同步
    │  Loopback
    ▼
手机端 Rust Daemon (127.0.0.1:18081)
```

---

## 一、前置准备

### 1. 电脑环境

- **Node.js `>= 20.0.0`**（无需 `npm install`、无需构建）。
- 验证方式：
  ```bash
  node -v
  node D:/Work/SkyNet/mcp/src/index.mjs --version
  ```
  > 下文所有示例路径中的 `D:/Work/SkyNet/mcp/src/index.mjs` 请替换为你的本机实际路径（macOS/Linux 如 `/Users/xxx/SkyNet/mcp/src/index.mjs`；Windows 在 JSON 中推荐使用正斜杠 `/` 或双反斜杠 `\\`）。

### 2. 手机端开启「桌面 Web 控制台」

1. 打开手机上的 **SkyNet**，进入 **工具 → 桌面 Web 控制台**，点击开启。
2. 记下页面或通知栏显示的 **局域网地址**（如 `192.168.1.23:18082`）和 **6 位配对码**（如 `482910`）。

#### 方式 A：同一局域网（Wi-Fi）
手机与电脑连在同一个 Wi-Fi，直接使用 `192.168.1.23`（默认端口 `18082` 可省略）。

#### 方式 B：USB 数据线（公司 Wi-Fi 隔离 / 无局域网推荐）
```bash
adb forward tcp:18082 tcp:18082
```
随后连接地址填 `127.0.0.1:18082` 即可。如果同时连了多台 USB 手机，分别映射到不同本地端口：
```bash
adb -s <设备A序列号> forward tcp:18082 tcp:18082
adb -s <设备B序列号> forward tcp:18083 tcp:18082
```
再分别配对 `127.0.0.1:18082` 和 `127.0.0.1:18083`。

---

## 二、选择权限档位

`skynet-mcp` 默认遵循**最小权限 + 默认脱敏**原则，按需要决定给 Agent 开放哪些参数：

| 档位 | 启动参数 | 开放能力 | 适用场景 |
| :--- | :--- | :--- | :--- |
| **只读安全档（推荐默认）** | *无额外参数* | 设备管理、抓包状态、应用查询、流量概览、表达式筛选、详情查看、双机 Diff、规则查看、脱敏 HAR 导出 | 日常查 Bug、分析接口、写文档、对比差异 |
| **只读 + 重放档** | `--enable-replay` | 上述全部 + `replay_request`（支持基于 `flow_id` 克隆重放） | 复现接口问题、调参数验证服务端行为 |
| **完整调试档** | `--enable-write` | 上述全部 + 启停抓包、配置目标应用、增删改重写/Mock 规则、放行/修改断点、清空流量 | 让 Agent 端到端构造 Mock、注入异常、控制抓包 |
| **允许查看明文凭据** | 追加 `--allow-secrets` | 允许显式传 `include_secrets: true` / `redact: false` 返回未脱敏内容 | 仅在确需排查 Token/Cookie 签名内容时临时开启 |

---

## 三、配置到常见 AI Agent / 客户端

配置完成后，**重启或重载**对应 Agent/客户端即可生效。

### 1. Antigravity（AGY CLI / IDE）

编辑全局配置文件 `~/.gemini/config/mcp_config.json`（Windows 为 `%USERPROFILE%\.gemini\config\mcp_config.json`）：

```json
{
  "mcpServers": {
    "skynet": {
      "command": "node",
      "args": ["D:/Work/SkyNet/mcp/src/index.mjs"]
    }
  }
}
```

如需开启完整调试档，把 `args` 改为：
```json
"args": ["D:/Work/SkyNet/mcp/src/index.mjs", "--enable-write"]
```

### 2. Claude Code（CLI）

直接使用命令添加（推荐使用绝对路径）：

```bash
# 只读模式（默认）
claude mcp add skynet -- node D:/Work/SkyNet/mcp/src/index.mjs

# 完整调试模式
claude mcp add skynet -- node D:/Work/SkyNet/mcp/src/index.mjs --enable-write
```

或在项目根目录创建 `.mcp.json`（团队/项目级共享配置）：
```json
{
  "mcpServers": {
    "skynet": {
      "command": "node",
      "args": ["D:/Work/SkyNet/mcp/src/index.mjs"]
    }
  }
}
```

### 3. Cursor

编辑全局 `~/.cursor/mcp.json` 或项目内 `.cursor/mcp.json`：

```json
{
  "mcpServers": {
    "skynet": {
      "command": "node",
      "args": ["D:/Work/SkyNet/mcp/src/index.mjs"]
    }
  }
}
```

### 4. VS Code（GitHub Copilot / MCP）

编辑项目内 `.vscode/mcp.json`（注意 VS Code 顶层字段为 `servers`，并可带 `"type": "stdio"`）：

```json
{
  "servers": {
    "skynet": {
      "type": "stdio",
      "command": "node",
      "args": ["D:/Work/SkyNet/mcp/src/index.mjs"]
    }
  }
}
```

### 5. Codex CLI

编辑 `~/.codex/config.toml`：

```toml
[mcp_servers.skynet]
command = "node"
args = ["D:/Work/SkyNet/mcp/src/index.mjs"]
```

或使用命令：
```bash
codex mcp add skynet -- node D:/Work/SkyNet/mcp/src/index.mjs
```

### 6. Claude Desktop / Cherry Studio / 其他通用 MCP 客户端

在客户端的 MCP 配置（如 Claude Desktop 的 `claude_desktop_config.json`）中添加标准 `mcpServers` 项：

```json
{
  "mcpServers": {
    "skynet": {
      "command": "node",
      "args": ["D:/Work/SkyNet/mcp/src/index.mjs"],
      "env": {
        "SKYNET_MCP_TIMEOUT_MS": "12000"
      }
    }
  }
}
```

---

## 四、首次连接与日常使用流程

### 第 1 步：在对话中配对手机

无需手动编辑 token 或修改 Agent 配置文件，直接在对话里告诉 Agent：

> “用 SkyNet 配对手机 `192.168.1.23`，配对码 `482910`，备注叫 `测试机A`。”

Agent 会调用 `pair_device`：
- 会话令牌自动以仅当前用户可读权限保存在 `~/.skynet/mcp-devices.json`，**不会在对话中回显**。
- 手机重启「桌面 Web 控制台」后配对码和令牌会刷新；下次出现 `401` 提示时，直接再说一次新配对码即可原地更新（若 Wi-Fi DHCP 改了 IP 也会自动更新）。

### 第 2 步：连接第二台手机（可选，多机协同）

> “再配对一台手机 `192.168.1.56`，配对码 `739104`，备注叫 `测试机B`。”

之后：
- 调用 `list_devices` 可一次查看全部设备的在线状态、抓包开关、流量条数和待处理断点数。
- `summarize_traffic`、`search_flows`、`export_har` 不指定 `device`（或传 `device: "all"`）会自动聚合所有在线手机。
- 若某一台手机离线或 token 过期，其余在线手机仍会正常返回，不会整体报错。

### 第 3 步：直接用自然语言指挥 Agent 干活

#### 场景 1：排查线上/测试环境的报错与慢接口
> “先帮我看看 SkyNet 最近 10 分钟里有没有 4xx/5xx 或超过 800ms 的接口，隐藏静态资源，重点分析前 3 个报错的响应体。”

Agent 的典型调用链：`summarize_traffic` → `search_flows` → `get_flow_detail(section="response")`。

#### 场景 2：按应用、路径或正文关键词精准检索
> “查一下 `com.example.shop` 里响应体包含 `quota` 或状态码非 200 的 POST 请求，只要 JSON 接口。”

`search_flows` 会直接把过滤条件交给手机端 `FlowFilterEngine`，无需手动在手机上点过滤，且**不会改动手机 App 当前界面上的过滤栏**。

#### 场景 3：只看大 JSON 响应里的某个字段（省 Token）
> “看下设备 A 上流量 `#108` 的响应里 `$.data.items[0]` 的内容，以及正文里包含 `error_code` 的行。”

`get_flow_detail` 支持：
- `section`：`overview` / `headers` / `request` / `response` / `websocket` / `all`
- `json_path`：先脱敏再提取（如 `$.data.items[-1]`）
- `body_grep`：只返回命中行或上下文片段
- `body_offset` + `max_body_chars`：分段翻页查看超长报文

#### 场景 4：双机对比（排查账号/机型/灰度差异）
> “对比一下测试机A 和 测试机B 上最近一次 `/v1/feed` 请求的差异，忽略常规追踪头。”

Agent 会找到两台设备各自对应的 `flow_id` 后调用 `diff_flows`，直接给出 Query、Header 与 JSON 字段级差异。

#### 场景 5：根据抓包自动生成代码或文档
> “根据 SkyNet 里 `/v1/order/` 相关的抓包，整理一份接口文档和对应的 TypeScript 类型定义及脱敏 cURL。”

#### 场景 6：重放请求与构造 Mock / 故障注入（需开启 `--enable-replay` 或 `--enable-write`）
> “把测试机A 的 `#108` 请求克隆重放一次，只把请求头 `X-Env` 改成 `staging`，看看返回什么。”
>
> “给测试机A 加一条 `map_local` 重写规则：拦截 `/v1/config`，返回 503 和 `{"code":503,"msg":"maintenance"}`，测完我再让你删掉。”
>
> “现在测试机A 有没有卡住的断点？把 `#7` 断点的响应体里 `vip` 改成 `true` 后放行。”

- `replay_request` 通过 `from_flow_id` 克隆时，会**在本地自动带上原始请求头（含真实登录态）发出请求**，同时依然对返回给 Agent 的响应做脱敏——既能真正复现登录接口，又不把凭据暴露给大模型。
- `manage_breakpoint(action="resolve")` 未传入的 `status` / `headers` / `body_text` 会自动保留原报文，不会误清空。

#### 场景 7：导出 HAR 给本地脚本或同事
> “把测试机A 最近抓到的包导出成一个脱敏 HAR 文件。”

`export_har` 会写入 `~/.skynet/exports/skynet-<时间戳>.har`（仅返回路径、条数和字节数，不会把几 MB 的 HAR 塞爆上下文）。

---

## 五、内置 Prompts 与 Resources

如果你的 AI 客户端支持 MCP Prompts / Resources（如 Claude Code、Cursor、Antigravity 等）：

### Prompts（快捷指令模板）
- `diagnose-failures`：参数 `device`、`app`、`since_minutes` —— 一键按“概览 → 筛选 → 抽样下钻 → 根因总结”流程排查异常和慢接口。
- `generate-api-spec`：参数 `query`、`format`（`markdown`/`typescript`/`kotlin`/`openapi`）—— 根据流量自动生成接口规范与脱敏 cURL。
- `compare-devices`：参数 `query`、`left_device`、`right_device` —— 对比两台手机访问同一接口的差异。

### Resources（只读知识资源）
- `skynet://filter-syntax`：SkyNet `FlowFilterEngine` 完整过滤表达式语法速查（`~d`、`~u`、`~m`、`~c`、`!~a`、`~b`/`~bq`/`~bs`、`~h`/`~hq`/`~hs`、`~dur`、`~size`、`~app`、`&`/`|`/`!`/`()` 等）。
- `skynet://devices`：本地已保存设备列表（不含令牌）。

---

## 六、完整工具与参数速查

### 工具清单

| 工具名 | 权限要求 | 作用 |
| :--- | :--- | :--- |
| `list_devices` | 默认 | 列出已保存设备并探测在线/鉴权/抓包/条数/待处理断点 |
| `pair_device` | 默认 | 使用 IP + 6 位配对码配对或更新令牌与地址 |
| `remove_device` | 默认 | 从本地配置移除设备（不影响手机） |
| `get_capture_status` | 默认 | 查看抓包配置与状态（自动把 `targetUids` 解析为应用名/包名） |
| `get_diagnostics` | 默认 | 获取设备诊断（Root、Daemon、CA 指纹与安装状态、LSPosed、Protobuf 协议数、自动放行域名与上游网络配置） |
| `list_apps` | 默认 | 按名称/包名/UID 检索手机已安装应用 |
| `summarize_traffic` | 默认 | 流量全局概览（状态分布、Top Host/接口、失败样本、慢请求） |
| `search_flows` | 默认 | `FlowFilterEngine` 表达式 + 结构化条件筛选（含 `only_marked`）、多机聚合、排序与分页 |
| `get_flow_detail` | 默认 | 单条详情（自动附带手机端 Protobuf/gRPC/编码 JSON 解码预览与星标备注；默认脱敏、剥离 base64、截断） |
| `diff_flows` | 默认 | 两条流量（支持跨设备）的 Query/Header/JSON/文本结构化 Diff |
| `list_rules` | 默认 | 查看重写规则、断点规则与待处理断点（默认脱敏） |
| `list_sessions` | 默认 | 列出手机已归档的历史抓包会话 |
| `export_har` | 默认 | 导出 HAR 1.2 到本地目录（默认 `redact=true`，支持多机合并） |
| `replay_request` | `--enable-replay` 或 `--enable-write` | 克隆已有流量局部覆盖后重放，或发自定义请求 |
| `set_capture` | `--enable-write` | 启停抓包、切换模式、支持 `target_packages` 自动解析 UID |
| `configure_network` | `--enable-write` | 配置上游代理（HTTP CONNECT / SOCKS5）、自定义 Hosts、忽略上游自签名 TLS 或清除自动放行域名 |
| `annotate_flow` | `--enable-write` | 为流量添加/清除星标与备注（同步到手机 App 与 Web） |
| `manage_session` | `--enable-write` | 归档当前会话、加载/重命名/删除历史会话 |
| `import_har` | `--enable-write` | 导入本地 `.har` 文件到手机（支持覆盖/追加及同步归档为会话） |
| `manage_rewrite_rule` | `--enable-write` | `upsert` / `toggle` / `delete` 重写规则（`rewrite_headers`/`map_local`/`map_remote`） |
| `manage_breakpoint` | `--enable-write` | `upsert_rule` / `toggle_rule` / `delete_rule` / `resolve` 待处理断点 |
| `clear_flows` | `--enable-write` | 清空指定设备流量（强制要求 `confirm: true`） |

### 启动参数与环境变量

CLI 参数优先级高于环境变量：

| CLI 参数 | 环境变量 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `--enable-write` | `SKYNET_MCP_ENABLE_WRITE=1` | 关闭 | 开启全部写操作与重放 |
| `--enable-replay` | `SKYNET_MCP_ENABLE_REPLAY=1` | 关闭 | 仅开启 `replay_request` |
| `--allow-secrets` | `SKYNET_MCP_ALLOW_SECRETS=1` | 关闭 | 允许 `include_secrets: true` / `redact: false` |
| `--config <path>` | `SKYNET_MCP_CONFIG` | `~/.skynet/mcp-devices.json` | 设备配置文件路径 |
| `--export-dir <path>` | `SKYNET_MCP_EXPORT_DIR` | `~/.skynet/exports` | HAR 导出目录 |
| `--device <nameOrId>` | `SKYNET_MCP_DEVICE` | 无 | 固定默认目标设备 |
| `--url <addr>` | `SKYNET_MCP_URL` | 无 | 临时设备地址（不落盘） |
| `--token <token>` | `SKYNET_MCP_TOKEN` | 空 | 配合 `--url` 使用的令牌 |
| `--timeout <ms>` | `SKYNET_MCP_TIMEOUT_MS` | `12000` | 单次请求超时（最小 `500`） |

---

## 七、安全机制

1. **全链路默认脱敏**：
   - 自动将 `Authorization`、`Proxy-Authorization`、`Cookie`、`Set-Cookie`、`x-api-key`、`*token*`、`*secret*`、`*api-key*` 等 Header，敏感 URL Query、`x-www-form-urlencoded` 表单字段、JSON 敏感键以及正文内联 `Bearer`/`Basic` 令牌替换为 `[REDACTED]`。
   - `get_flow_detail` 使用 `json_path` 时先脱敏再提取，防止绕过。
   - 未显式传 `--allow-secrets` 时，任何要求明文（`include_secrets: true` / `redact: false`）的调用都会被拒绝。
2. **上下文防爆**：
   - `search_flows` 默认每页 `30` 条（最大 `200`）。
   - `get_flow_detail` 默认剥离 `req_body_base64`/`res_body_base64`，单正文默认截断至 `8000` 字符并返回 `truncated` 与 `omitted_chars`。
   - `export_har` 只落盘返回路径，且强制清洗文件名防止路径穿越。
3. **写操作隔离**：
   - 默认只注册只读工具，Agent 看不到也无法调用写工具。
   - `clear_flows` 额外要求 `confirm: true`。

---

## 八、常见问题排查

| 现象 | 原因 | 解决方法 |
| :--- | :--- | :--- |
| Agent 启动后看不到 `skynet` 工具 | Node 版本过低（`< 20`）、路径写错或未重启客户端 | 在终端执行 `node D:/Work/SkyNet/mcp/src/index.mjs --version` 确认返回版本号；检查 JSON 路径转义并重启客户端 |
| 报错 `OFFLINE / 无法连接设备` | 手机锁屏休眠、桌面 Web 已停止、不在同一局域网或 Wi-Fi 开启 AP 隔离 | 确认手机通知栏显示「SkyNet 桌面 Web 已开启」；优先改用 `adb forward tcp:18082 tcp:18082` 并连 `127.0.0.1:18082` |
| 报错 `401 / UNAUTHORIZED` | 手机重启了桌面 Web 控制台，原配对码和令牌已失效 | 查看手机新的 6 位配对码，在对话中让 Agent 再调一次 `pair_device` |
| 报错 `白名单模式下请先选择至少一个目标应用` | 手机处于 `whitelist` 模式且 `targetUids` 为空 | 先用 `list_apps` 查包名，再用 `set_capture(target_packages=[...], capturing=true)`（或在手机/Web 端勾选应用） |
| 报错 `未启用 --allow-secrets` / 看不到写工具 | 启动参数未开启对应开关 | 按本文「二、选择权限档位」在 MCP 配置的 `args` 中补充 `--enable-write` / `--enable-replay` / `--allow-secrets` 并重启客户端 |
| 多台设备时提示“请指定 device 参数” | 单设备工具（如 `get_flow_detail`、`set_capture`）在未设默认设备且保存了多台手机时无法猜测目标 | 在对话中说明设备别名，或在启动参数中加 `--device <别名>`，或用 `pair_device(..., set_default=true)` 设为默认 |

#!/usr/bin/env node
import { readFileSync, realpathSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { McpServer, startStdioTransport } from "./protocol.mjs";
import { DEFAULT_CONFIG_PATH, DEFAULT_EXPORT_DIR, DeviceStore } from "./store.mjs";
import { registerTools } from "./tools.mjs";
import { registerResourcesAndPrompts } from "./resources.mjs";

const __dirname = dirname(fileURLToPath(import.meta.url));
const pkg = JSON.parse(readFileSync(join(__dirname, "..", "package.json"), "utf8"));

const SERVER_INSTRUCTIONS = [
  "SkyNet MCP bridges AI tools to one or more Android phones running SkyNet's LAN Remote Web gateway (/remote-api/v1).",
  "Start with list_devices / summarize_traffic before calling search_flows or get_flow_detail to keep context compact.",
  "Sensitive headers, query params, JSON fields, and inline Bearer/Basic tokens are redacted by default.",
  "If a device is missing or returns 401 after restarting Remote Web, ask the user for the phone IP and 6-digit pairing code and call pair_device.",
  "Read resource skynet://filter-syntax for FlowFilterEngine expression syntax."
].join(" ");

function envBool(env, name, fallback = false) {
  const raw = env[name];
  if (raw === undefined) return fallback;
  return ["1", "true", "yes", "on"].includes(String(raw).trim().toLowerCase());
}

export function parseArgs(argv, env = process.env) {
  const opts = {
    help: false,
    version: false,
    enableWrite: envBool(env, "SKYNET_MCP_ENABLE_WRITE", false),
    enableReplay: envBool(env, "SKYNET_MCP_ENABLE_REPLAY", false),
    allowSecrets: envBool(env, "SKYNET_MCP_ALLOW_SECRETS", false),
    configPath: env.SKYNET_MCP_CONFIG || DEFAULT_CONFIG_PATH,
    exportDir: env.SKYNET_MCP_EXPORT_DIR || DEFAULT_EXPORT_DIR,
    defaultDevice: env.SKYNET_MCP_DEVICE || null,
    ephemeralUrl: env.SKYNET_MCP_URL || null,
    ephemeralToken: env.SKYNET_MCP_TOKEN || "",
    timeoutMs: Number(env.SKYNET_MCP_TIMEOUT_MS) || 12_000
  };

  const nextVal = (i, flag) => {
    if (i + 1 >= argv.length) throw new Error(`参数 ${flag} 缺少取值`);
    return argv[i + 1];
  };

  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    switch (arg) {
      case "-h":
      case "--help":
        opts.help = true;
        break;
      case "-v":
      case "--version":
        opts.version = true;
        break;
      case "--enable-write":
        opts.enableWrite = true;
        break;
      case "--enable-replay":
        opts.enableReplay = true;
        break;
      case "--allow-secrets":
        opts.allowSecrets = true;
        break;
      case "--config":
        opts.configPath = nextVal(i, arg);
        i++;
        break;
      case "--export-dir":
        opts.exportDir = nextVal(i, arg);
        i++;
        break;
      case "--device":
        opts.defaultDevice = nextVal(i, arg);
        i++;
        break;
      case "--url":
        opts.ephemeralUrl = nextVal(i, arg);
        i++;
        break;
      case "--token":
        opts.ephemeralToken = nextVal(i, arg);
        i++;
        break;
      case "--timeout":
        opts.timeoutMs = Number(nextVal(i, arg));
        if (!Number.isFinite(opts.timeoutMs) || opts.timeoutMs < 500) {
          throw new Error("--timeout 必须为不小于 500 的毫秒数");
        }
        i++;
        break;
      default:
        throw new Error(`未知参数: ${arg}（使用 --help 查看用法）`);
    }
  }
  return opts;
}

function printHelp() {
  const text = `skynet-mcp v${pkg.version} — SkyNet LAN Remote Web MCP stdio bridge

用法:
  node mcp/src/index.mjs [选项]

选项:
  --enable-write        启用写操作（set_capture / manage_rewrite_rule / manage_breakpoint / clear_flows，同时含 replay_request）
  --enable-replay       仅启用 replay_request（保持其余写操作关闭）
  --allow-secrets       允许工具通过 include_secrets=true 或 redact=false 返回未脱敏凭据
  --config <path>       设备配置文件路径（默认: ${DEFAULT_CONFIG_PATH}）
  --export-dir <path>   HAR 导出目录（默认: ${DEFAULT_EXPORT_DIR}）
  --device <nameOrId>   默认目标设备（单设备及聚合工具默认限定到该设备）
  --url <addr>          临时指定单个设备地址（如 192.168.1.23 或 http://127.0.0.1:18082）
  --token <token>       配合 --url 使用的会话令牌
  --timeout <ms>        单次 HTTP 请求超时毫秒数（默认: 12000）
  -v, --version         显示版本号
  -h, --help            显示帮助

环境变量:
  SKYNET_MCP_ENABLE_WRITE, SKYNET_MCP_ENABLE_REPLAY, SKYNET_MCP_ALLOW_SECRETS,
  SKYNET_MCP_CONFIG, SKYNET_MCP_EXPORT_DIR, SKYNET_MCP_DEVICE,
  SKYNET_MCP_URL, SKYNET_MCP_TOKEN, SKYNET_MCP_TIMEOUT_MS
`;
  process.stderr.write(text);
}

export function createSkyNetMcpServer(config) {
  const store = new DeviceStore({
    configPath: config.configPath,
    defaultDevice: config.defaultDevice,
    ephemeralUrl: config.ephemeralUrl,
    ephemeralToken: config.ephemeralToken
  });
  const server = new McpServer({
    name: pkg.name,
    version: pkg.version,
    instructions: SERVER_INSTRUCTIONS
  });
  registerTools(server, { store, config });
  registerResourcesAndPrompts(server, { store, config });
  return { server, store };
}

function isExecutedDirectly() {
  if (!process.argv[1]) return false;
  try {
    return realpathSync(fileURLToPath(import.meta.url)) === realpathSync(resolve(process.argv[1]));
  } catch {
    return fileURLToPath(import.meta.url) === resolve(process.argv[1]);
  }
}

if (isExecutedDirectly()) {
  let config;
  try {
    config = parseArgs(process.argv.slice(2));
  } catch (err) {
    process.stderr.write(`错误: ${err.message}\n`);
    process.exit(1);
  }
  if (config.help) {
    printHelp();
    process.exit(0);
  }
  if (config.version) {
    process.stdout.write(`${pkg.version}\n`);
    process.exit(0);
  }

  const { server } = createSkyNetMcpServer(config);
  const rl = startStdioTransport(server);
  rl.on("close", () => process.exit(0));
}

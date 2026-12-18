import { mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { basename, join } from "node:path";
import { clientFor, SkyNetClient } from "./client.mjs";
import { displayName, normalizeAddress } from "./store.mjs";
import {
  diffFlowDetails,
  extractJsonPath,
  getHeaderValue,
  looksLikeJson,
  redactBodyText,
  redactHeaders,
  redactJsonValue,
  redactUrl,
  sliceText
} from "./redact.mjs";

const READ_ONLY = { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false };
const LOCAL_STATE = { readOnlyHint: false, destructiveHint: false, idempotentHint: true, openWorldHint: false };
const MUTATING = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false };
const REPLAY_HINT = { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: true };
const DESTRUCTIVE = { readOnlyHint: false, destructiveHint: true, idempotentHint: true, openWorldHint: false };

function shouldRedact(args, config) {
  if (args?.include_secrets === true) {
    if (!config.allowSecrets) {
      throw new Error(
        "当前服务未启用 --allow-secrets，禁止返回未脱敏凭据。如需查看原文，请使用 --allow-secrets（或 SKYNET_MCP_ALLOW_SECRETS=1）启动 skynet-mcp。"
      );
    }
    return false;
  }
  return true;
}

function clampInt(value, fallback, min, max) {
  const n = Number(value);
  if (!Number.isFinite(n)) return fallback;
  return Math.min(Math.max(Math.trunc(n), min), max);
}

function formatDeviceError(device, err) {
  return {
    device_id: device.deviceId,
    device_name: displayName(device),
    address: device.address,
    code: err?.code || "ERROR",
    status: err?.status || 0,
    error: err?.message || String(err)
  };
}

function escapeFilterQuote(value) {
  return String(value).replace(/\\/g, "\\\\").replace(/"/g, '\\"');
}

function buildFilterRequest(args) {
  let query = String(args.query ?? "").trim();
  const selectedAppUids = Array.isArray(args.selected_app_uids)
    ? args.selected_app_uids.map(Number).filter((n) => Number.isInteger(n) && n >= 0)
    : [];

  if (args.app !== undefined && args.app !== null && String(args.app).trim() !== "") {
    const rawApp = String(args.app).trim();
    if (/^\d+$/.test(rawApp)) {
      selectedAppUids.push(Number(rawApp));
    } else {
      const appExpr = `~app "${escapeFilterQuote(rawApp)}"`;
      query = query ? `(${query}) & ${appExpr}` : appExpr;
    }
  }

  return {
    query,
    bodyQuery: String(args.body_query ?? ""),
    reqBodyQuery: String(args.req_body_query ?? ""),
    resBodyQuery: String(args.res_body_query ?? ""),
    headerQuery: String(args.header_query ?? ""),
    useRegex: Boolean(args.use_regex),
    invertMatch: Boolean(args.invert_match),
    hideAssets: Boolean(args.hide_assets),
    onlyRewritten: Boolean(args.only_rewritten),
    onlyMarked: Boolean(args.only_marked),
    methods: Array.isArray(args.methods) ? args.methods.map((m) => String(m).toUpperCase()).filter(Boolean) : [],
    statusGroups: Array.isArray(args.status_groups)
      ? args.status_groups.map((s) => String(s).toLowerCase()).filter(Boolean)
      : [],
    contentCategories: Array.isArray(args.content_categories)
      ? args.content_categories.map((c) => String(c).toUpperCase()).filter(Boolean)
      : [],
    protocolFilter: args.protocol ? String(args.protocol).toUpperCase() : "ALL",
    minDurationMs: Math.max(Number(args.min_duration_ms) || 0, 0),
    minResponseBytes: Math.max(Number(args.min_response_bytes) || 0, 0),
    focusHosts: Array.isArray(args.focus_hosts) ? args.focus_hosts.map(String).filter(Boolean) : [],
    excludeHosts: Array.isArray(args.exclude_hosts) ? args.exclude_hosts.map(String).filter(Boolean) : [],
    selectedAppUids: [...new Set(selectedAppUids)]
  };
}

function formatFlowSummary(flow, device, appNameMap, redact, annotation = null) {
  const item = {
    device_id: device.deviceId,
    device_name: displayName(device),
    id: flow.id,
    uid: flow.uid,
    app_name: appNameMap.get(flow.uid) || (flow.uid >= 0 ? `uid:${flow.uid}` : ""),
    method: flow.method,
    url: redact ? redactUrl(flow.url) : flow.url,
    host: flow.host,
    path: redact ? redactUrl(flow.path) : flow.path,
    protocol: flow.protocol,
    status: flow.status,
    content_type: flow.content_type || "",
    req_size: flow.req_size ?? 0,
    res_size: flow.res_size ?? 0,
    duration_ms: flow.duration_ms ?? 0,
    timestamp_ms: flow.timestamp_ms ?? 0
  };
  if (flow.error) item.error = flow.error;
  if (flow.rewritten) item.rewritten = true;
  if (flow.matched_rule) item.matched_rule = flow.matched_rule;
  if (flow.ws_frame_count) item.ws_frame_count = flow.ws_frame_count;
  if (annotation?.marker) item.marker = annotation.marker;
  if (annotation?.comment) item.comment = annotation.comment;
  return item;
}

function formatBodySection({ text, base64, isBinary, sizeBytes, textTruncated, contentType, redact, opts }) {
  const rawText = String(text ?? "");
  const out = {
    content_type: contentType || "",
    is_binary: Boolean(isBinary),
    size_bytes: sizeBytes ?? 0,
    daemon_text_truncated: Boolean(textTruncated)
  };
  if (base64) {
    out.base64_omitted = true;
    out.base64_chars = base64.length;
  }
  if (!rawText) {
    out.text = "";
    out.total_chars = 0;
    out.truncated = Boolean(textTruncated);
    return out;
  }

  let prepared = redact ? redactBodyText(rawText, contentType) : rawText;

  if (opts.jsonPath) {
    if (!looksLikeJson(contentType, rawText)) {
      out.json_path_error = `目标 body 不是 JSON（content-type=${contentType || "unknown"}）`;
    } else {
      try {
        const parsed = JSON.parse(rawText);
        const safeRoot = redact ? redactJsonValue(parsed) : parsed;
        const extracted = extractJsonPath(safeRoot, opts.jsonPath);
        if (!extracted.found) {
          out.json_path_error = extracted.error;
          return out;
        }
        prepared =
          typeof extracted.value === "string" ? extracted.value : JSON.stringify(extracted.value, null, 2);
        out.json_path = opts.jsonPath;
      } catch {
        out.json_path_error = "JSON 解析失败（可能已被 daemon 截断）";
      }
    }
  }

  const sliced = sliceText(prepared, {
    offset: opts.offset,
    maxChars: opts.maxChars,
    grep: opts.grep
  });
  Object.assign(out, sliced);
  out.truncated = Boolean(sliced.truncated || textTruncated);
  return out;
}

function statusBucket(flow) {
  if (flow.error || !flow.status) return "err";
  if (flow.status >= 200 && flow.status < 300) return "2xx";
  if (flow.status >= 300 && flow.status < 400) return "3xx";
  if (flow.status >= 400 && flow.status < 500) return "4xx";
  if (flow.status >= 500 && flow.status < 600) return "5xx";
  return `${Math.floor(flow.status / 100)}xx`;
}

function normalizeEndpointPath(path) {
  const clean = String(path || "/").split("?")[0];
  return clean.length > 100 ? clean.slice(0, 100) + "…" : clean;
}

function toHeaderPairs(input) {
  if (!input) return [];
  if (Array.isArray(input)) {
    return input
      .filter((p) => Array.isArray(p) && p.length >= 2)
      .map((p) => [String(p[0]), String(p[1])]);
  }
  if (typeof input === "object") {
    return Object.entries(input).map(([k, v]) => [String(k), String(v ?? "")]);
  }
  return [];
}

function sanitizeFilename(input, fallback) {
  const base = basename(String(input || "").trim()).replace(/[^a-zA-Z0-9._-]/g, "_");
  if (!base || base === "." || base === "..") return fallback;
  return base.endsWith(".har") ? base : `${base}.har`;
}

export function registerTools(server, { store, config }) {
  // ---------------- 1. Device management ----------------

  server.registerTool(
    {
      name: "list_devices",
      description:
        "列出已保存的 SkyNet 手机设备，并可选探测每台设备的在线状态、鉴权状态、抓包开关、流量数和待处理断点数。",
      inputSchema: {
        type: "object",
        properties: {
          probe: { type: "boolean", description: "是否联网探测在线与抓包状态（默认 true）", default: true }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const probe = args.probe !== false;
      const devices = store.list();
      const defaultId = store.getDefaultId();
      const results = await Promise.all(
        devices.map(async (dev) => {
          const base = {
            device_id: dev.deviceId,
            device_name: dev.deviceName,
            alias: dev.alias || "",
            display_name: displayName(dev),
            address: dev.address,
            is_default: dev.deviceId === defaultId,
            ephemeral: Boolean(dev.ephemeral),
            has_token: Boolean(dev.token)
          };
          if (!probe) return base;
          const client = clientFor(dev, 4000);
          try {
            const info = await client.getDevice();
            base.app_version = info.appVersion || "";
            if (info.paired) {
              const cap = await client.getCapture();
              return {
                ...base,
                status: "online",
                capturing: Boolean(cap.capturing),
                mode: cap.mode,
                flow_count: cap.flowCount ?? 0,
                pending_breakpoints: cap.pendingBreakpoints ?? 0
              };
            }
            return { ...base, status: "unauthorized", message: "需要调用 pair_device 重新配对" };
          } catch (err) {
            return { ...base, status: "offline", error: err.message };
          }
        })
      );
      return {
        config_path: store.configPath,
        mode: {
          enable_write: Boolean(config.enableWrite),
          enable_replay: Boolean(config.enableReplay || config.enableWrite),
          allow_secrets: Boolean(config.allowSecrets)
        },
        devices: results
      };
    }
  );

  server.registerTool(
    {
      name: "pair_device",
      description:
        "使用手机 SkyNet「桌面 Web 控制台」显示的 6 位配对码配对（或更新 IP/重新配对）设备，并保存会话令牌到本地配置文件。",
      inputSchema: {
        type: "object",
        properties: {
          host: {
            type: "string",
            description: "手机 IP 或地址，默认端口 18082 可省略（如 192.168.1.23 或 127.0.0.1:18082）"
          },
          code: { type: "string", description: "手机上显示的 6 位配对码" },
          alias: { type: "string", description: "可选备注名，方便后续通过 device 参数引用" },
          set_default: { type: "boolean", description: "是否设为默认单设备目标（默认首台设备自动设为默认）" }
        },
        required: ["host", "code"],
        additionalProperties: false
      },
      annotations: LOCAL_STATE
    },
    async (args) => {
      const address = normalizeAddress(args.host);
      const code = String(args.code ?? "").trim();
      if (!code) throw new Error("配对码不能为空");
      const client = new SkyNetClient(address, "", { timeoutMs: config.timeoutMs });
      const resp = await client.pair(code);
      const saved = store.upsert(
        {
          deviceId: resp.deviceId,
          deviceName: resp.deviceName,
          alias: args.alias,
          address,
          token: resp.token
        },
        { setDefault: Boolean(args.set_default) }
      );
      return {
        ok: true,
        device_id: saved.deviceId,
        device_name: saved.deviceName,
        alias: saved.alias,
        display_name: displayName(saved),
        address: saved.address,
        is_default: store.getDefaultId() === saved.deviceId,
        note: "会话令牌已安全保存到本地配置文件（未在响应中回显）。"
      };
    }
  );

  server.registerTool(
    {
      name: "remove_device",
      description: "从本地 MCP 配置中移除已保存的设备（不会影响手机端服务或数据）。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: "设备 ID、别名或名称" }
        },
        required: ["device"],
        additionalProperties: false
      },
      annotations: LOCAL_STATE
    },
    async (args) => {
      const removed = store.remove(args.device);
      return { ok: true, removed_device_id: removed.deviceId, removed_name: displayName(removed) };
    }
  );

  // ---------------- 2. Read-only inspection ----------------

  server.registerTool(
    {
      name: "get_capture_status",
      description: "获取一台或全部已配对设备的抓包状态与配置（模式、目标 UID/应用、bypass 域名、端口、流量数、待处理断点数）。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 查询全部设备' },
          resolve_apps: { type: "boolean", description: "是否把 targetUids 解析为应用名/包名（默认 true）", default: true }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const devices = store.resolveMany(args.device);
      const resolveApps = args.resolve_apps !== false;
      const items = [];
      const errors = [];
      await Promise.all(
        devices.map(async (dev) => {
          const client = clientFor(dev, config.timeoutMs);
          try {
            const cap = await client.getCapture();
            let targetApps;
            if (resolveApps && Array.isArray(cap.targetUids) && cap.targetUids.length) {
              try {
                const appsRes = await client.listApps(true);
                const byUid = new Map((appsRes.apps || []).map((a) => [a.uid, a]));
                targetApps = cap.targetUids.map((uid) => {
                  const a = byUid.get(uid);
                  return a ? { uid, app_name: a.appName, package_name: a.packageName } : { uid };
                });
              } catch {
                // Non-fatal.
              }
            }
            items.push({
              device_id: dev.deviceId,
              device_name: displayName(dev),
              address: dev.address,
              ...cap,
              ...(targetApps ? { target_apps: targetApps } : {})
            });
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );
      if (!items.length && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }
      return { devices: items, ...(errors.length ? { errors } : {}) };
    }
  );

  server.registerTool(
    {
      name: "get_diagnostics",
      description:
        "获取设备抓包环境诊断（Root、Daemon 版本、CA 证书指纹与系统信任安装状态、LSPosed 激活状态、Protobuf 协议文件数、自动放行域名列表与当前上游网络配置），用于排查为什么抓不到包或 HTTPS 解密失败。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 查询全部设备' },
          include_secrets: { type: "boolean", description: "是否返回上游代理密码原文（需 --allow-secrets）", default: false }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const devices = store.resolveMany(args.device);
      const items = [];
      const errors = [];
      await Promise.all(
        devices.map(async (dev) => {
          const client = clientFor(dev, config.timeoutMs);
          try {
            const [diag, net] = await Promise.all([
              client.getDiagnostics(),
              client.getNetworkConfig().catch(() => null)
            ]);
            let safeNet = net;
            if (safeNet?.upstreamProxy && redact && safeNet.upstreamProxy.password) {
              safeNet = {
                ...safeNet,
                upstreamProxy: { ...safeNet.upstreamProxy, password: "[REDACTED]" }
              };
            }
            items.push({
              device_id: dev.deviceId,
              device_name: displayName(dev),
              address: dev.address,
              ...diag,
              ...(safeNet ? { network_config: safeNet } : {})
            });
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );
      if (!items.length && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }
      return { devices: items, ...(errors.length ? { errors } : {}) };
    }
  );

  server.registerTool(
    {
      name: "list_apps",
      description: "查询手机已安装应用（用于查找 UID 或包名以过滤或配置抓包范围）。支持关键字筛选与分页限制。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: "设备 ID/别名/名称（单设备时可省略）" },
          query: { type: "string", description: "按应用名、包名或 UID 模糊筛选" },
          include_system: { type: "boolean", description: "是否包含系统应用（默认 false）", default: false },
          limit: { type: "integer", description: "最多返回条数（默认 50，最大 200）", default: 50 }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const dev = store.resolveSingle(args.device);
      const client = clientFor(dev, config.timeoutMs);
      const res = await client.listApps(Boolean(args.include_system));
      const all = Array.isArray(res.apps) ? res.apps : [];
      const q = String(args.query ?? "").trim().toLowerCase();
      const filtered = q
        ? all.filter(
            (a) =>
              String(a.appName || "").toLowerCase().includes(q) ||
              String(a.packageName || "").toLowerCase().includes(q) ||
              String(a.uid) === q
          )
        : all;
      const limit = clampInt(args.limit, 50, 1, 200);
      return {
        device_id: dev.deviceId,
        device_name: displayName(dev),
        total: all.length,
        matched: filtered.length,
        apps: filtered.slice(0, limit).map((a) => ({
          uid: a.uid,
          app_name: a.appName,
          package_name: a.packageName,
          is_system: Boolean(a.isSystem)
        }))
      };
    }
  );

  server.registerTool(
    {
      name: "summarize_traffic",
      description:
        "汇总当前（或指定过滤条件/时间窗口内）抓包流量概览：状态码分布、报错样本、Top Host、Top 接口、慢请求 Top 10 与涉及应用。排查问题建议先调用此工具再下钻。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 聚合全部设备' },
          query: { type: "string", description: "FlowFilterEngine 过滤表达式（参见 skynet://filter-syntax）" },
          app: { type: "string", description: "按应用名、包名或 UID 筛选" },
          hide_assets: { type: "boolean", description: "是否隐藏图片/JS/CSS/字体（默认 false）", default: false },
          since_minutes: { type: "number", description: "仅统计最近 N 分钟内的流量" },
          slow_threshold_ms: { type: "integer", description: "慢请求阈值 ms（默认 500）", default: 500 },
          include_secrets: { type: "boolean", description: "是否关闭 URL 脱敏（需 --allow-secrets）", default: false }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const devices = store.resolveMany(args.device);
      const filterReq = buildFilterRequest(args);
      const cutoff =
        Number(args.since_minutes) > 0 ? Date.now() - Number(args.since_minutes) * 60_000 : 0;
      const slowMs = clampInt(args.slow_threshold_ms, 500, 1, 600_000);

      const allItems = [];
      const errors = [];
      const perDevice = [];
      let totalStored = 0;

      await Promise.all(
        devices.map(async (dev) => {
          try {
            const res = await clientFor(dev, config.timeoutMs).filterFlows(filterReq);
            const appMap = new Map((res.capturedApps || []).map((a) => [a.uid, a.appName]));
            let flows = Array.isArray(res.flows) ? res.flows : [];
            if (cutoff > 0) flows = flows.filter((f) => (f.timestamp_ms || 0) >= cutoff);
            totalStored += res.total ?? 0;
            perDevice.push({
              device_id: dev.deviceId,
              device_name: displayName(dev),
              stored: res.total ?? 0,
              matched: flows.length,
              ...(res.syntaxWarning ? { syntax_warning: res.syntaxWarning } : {})
            });
            for (const f of flows) allItems.push(formatFlowSummary(f, dev, appMap, redact));
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );

      if (!perDevice.length && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }

      const statusDist = {};
      const hostStats = new Map();
      const endpointStats = new Map();
      const appStats = new Map();
      const failureSamples = [];

      for (const f of allItems) {
        const bucket = statusBucket(f);
        statusDist[bucket] = (statusDist[bucket] || 0) + 1;
        const isErr = bucket === "4xx" || bucket === "5xx" || bucket === "err";

        const hs = hostStats.get(f.host) || { host: f.host, count: 0, errors: 0, total_ms: 0, max_ms: 0 };
        hs.count++;
        if (isErr) hs.errors++;
        hs.total_ms += f.duration_ms;
        if (f.duration_ms > hs.max_ms) hs.max_ms = f.duration_ms;
        hostStats.set(f.host, hs);

        const epKey = `${f.method} ${f.host}${normalizeEndpointPath(f.path)}`;
        const es = endpointStats.get(epKey) || { endpoint: epKey, count: 0, errors: 0, max_ms: 0 };
        es.count++;
        if (isErr) es.errors++;
        if (f.duration_ms > es.max_ms) es.max_ms = f.duration_ms;
        endpointStats.set(epKey, es);

        const appKey = f.app_name || `uid:${f.uid}`;
        appStats.set(appKey, (appStats.get(appKey) || 0) + 1);

        if (isErr) failureSamples.push(f);
      }

      failureSamples.sort((a, b) => b.timestamp_ms - a.timestamp_ms);
      const slowRequests = allItems
        .filter((f) => f.duration_ms >= slowMs)
        .sort((a, b) => b.duration_ms - a.duration_ms)
        .slice(0, 10);

      return {
        redacted: redact,
        total_stored: totalStored,
        matched: allItems.length,
        devices: perDevice,
        status_distribution: statusDist,
        top_hosts: [...hostStats.values()]
          .sort((a, b) => b.count - a.count)
          .slice(0, 15)
          .map((h) => ({
            host: h.host,
            count: h.count,
            errors: h.errors,
            avg_ms: Math.round(h.total_ms / h.count),
            max_ms: h.max_ms
          })),
        top_endpoints: [...endpointStats.values()]
          .sort((a, b) => b.errors - a.errors || b.count - a.count)
          .slice(0, 15),
        apps: [...appStats.entries()]
          .sort((a, b) => b[1] - a[1])
          .slice(0, 15)
          .map(([app_name, count]) => ({ app_name, count })),
        recent_failures: failureSamples.slice(0, 15),
        slow_threshold_ms: slowMs,
        slow_requests: slowRequests,
        ...(errors.length ? { errors } : {})
      };
    }
  );

  server.registerTool(
    {
      name: "search_flows",
      description:
        "按表达式或结构化条件筛选抓包记录（完整复用手机端 FlowFilterEngine），支持多设备聚合、排序和分页。URL 查询参数默认脱敏。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 聚合全部设备' },
          query: { type: "string", description: "FlowFilterEngine 过滤表达式（参见 skynet://filter-syntax）" },
          app: { type: "string", description: "按应用名、包名或 UID 筛选" },
          body_query: { type: "string", description: "搜索请求或响应正文（含 WS 帧）" },
          req_body_query: { type: "string", description: "仅搜索请求正文" },
          res_body_query: { type: "string", description: "仅搜索响应正文" },
          header_query: { type: "string", description: "搜索请求或响应标头" },
          use_regex: { type: "boolean", default: false },
          invert_match: { type: "boolean", default: false },
          hide_assets: { type: "boolean", description: "隐藏图片/JS/CSS/字体", default: false },
          only_rewritten: { type: "boolean", default: false },
          only_marked: { type: "boolean", description: "仅返回已星标的流量", default: false },
          methods: { type: "array", items: { type: "string" } },
          status_groups: {
            type: "array",
            items: { type: "string", enum: ["2xx", "3xx", "4xx", "5xx", "err"] }
          },
          content_categories: {
            type: "array",
            items: {
              type: "string",
              enum: ["JSON", "HTML_XML", "JS_CSS", "IMAGE", "MEDIA", "TEXT", "BINARY", "WS"]
            }
          },
          protocol: { type: "string", enum: ["ALL", "HTTPS", "HTTP", "WS"], default: "ALL" },
          min_duration_ms: { type: "integer" },
          min_response_bytes: { type: "integer" },
          focus_hosts: { type: "array", items: { type: "string" } },
          exclude_hosts: { type: "array", items: { type: "string" } },
          selected_app_uids: { type: "array", items: { type: "integer" } },
          since_minutes: { type: "number", description: "仅返回最近 N 分钟内的记录" },
          since_timestamp_ms: { type: "integer", description: "仅返回 timestamp_ms 大于此值的记录" },
          since_id: { type: "integer", description: "仅返回 id 大于此值的记录（仅单设备查询可用）" },
          sort: {
            type: "string",
            enum: ["newest", "oldest", "slowest", "largest"],
            default: "newest"
          },
          limit: { type: "integer", description: "每页条数（默认 30，最大 200）", default: 30 },
          offset: { type: "integer", description: "分页偏移（默认 0）", default: 0 },
          include_secrets: { type: "boolean", description: "是否关闭 URL 脱敏（需 --allow-secrets）", default: false }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const devices = store.resolveMany(args.device);
      if (args.since_id !== undefined && devices.length > 1) {
        throw new Error("since_id 仅在单设备查询时有效（多设备 ID 各自独立），请指定 device 或改用 since_timestamp_ms / since_minutes。");
      }

      const filterReq = buildFilterRequest(args);
      const cutoff =
        Number(args.since_timestamp_ms) > 0
          ? Number(args.since_timestamp_ms)
          : Number(args.since_minutes) > 0
            ? Date.now() - Number(args.since_minutes) * 60_000
            : 0;
      const sinceId = args.since_id !== undefined ? Number(args.since_id) : null;

      const merged = [];
      const errors = [];
      const warnings = [];
      const hostCounts = new Map();
      let totalStored = 0;

      await Promise.all(
        devices.map(async (dev) => {
          try {
            const res = await clientFor(dev, config.timeoutMs).filterFlows(filterReq);
            const appMap = new Map((res.capturedApps || []).map((a) => [a.uid, a.appName]));
            const annMap = new Map((res.annotations || []).map((a) => [`${a.id}:${a.timestampMs}`, a]));
            totalStored += res.total ?? 0;
            if (res.syntaxWarning) warnings.push({ device: displayName(dev), warning: res.syntaxWarning });
            for (const h of res.topHosts || []) {
              hostCounts.set(h.host, (hostCounts.get(h.host) || 0) + h.count);
            }
            for (const f of res.flows || []) {
              if (cutoff > 0 && (f.timestamp_ms || 0) <= cutoff) continue;
              if (sinceId !== null && Number.isFinite(sinceId) && f.id <= sinceId) continue;
              const ann = annMap.get(`${f.id}:${f.timestamp_ms || 0}`) || null;
              merged.push(formatFlowSummary(f, dev, appMap, redact, ann));
            }
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );

      if (!merged.length && errors.length === devices.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }

      const sort = args.sort || "newest";
      merged.sort((a, b) => {
        if (sort === "oldest") return a.timestamp_ms - b.timestamp_ms || a.id - b.id;
        if (sort === "slowest") return b.duration_ms - a.duration_ms;
        if (sort === "largest") return b.res_size - a.res_size;
        return b.timestamp_ms - a.timestamp_ms || b.id - a.id;
      });

      const limit = clampInt(args.limit, 30, 1, 200);
      const offset = clampInt(args.offset, 0, 0, 1_000_000);
      const page = merged.slice(offset, offset + limit);

      return {
        redacted: redact,
        total_stored: totalStored,
        matched: merged.length,
        offset,
        limit,
        has_more: offset + page.length < merged.length,
        flows: page,
        top_hosts: [...hostCounts.entries()]
          .sort((a, b) => b[1] - a[1])
          .slice(0, 15)
          .map(([host, count]) => ({ host, count })),
        ...(warnings.length ? { syntax_warnings: warnings } : {}),
        ...(errors.length ? { errors } : {})
      };
    }
  );

  server.registerTool(
    {
      name: "get_flow_detail",
      description:
        "获取单条抓包记录详情。默认剥离 base64、脱敏敏感 Header/Query/JSON/Bearer，并按 max_body_chars 截断。支持按 section 分段、body_offset 翻页、body_grep 搜索片段及 json_path 提取字段。",
      inputSchema: {
        type: "object",
        properties: {
          flow_id: { type: "integer", description: "流量 ID" },
          device: { type: "string", description: "设备 ID/别名/名称（单设备时可省略）" },
          section: {
            type: "string",
            enum: ["all", "overview", "headers", "request", "response", "websocket"],
            default: "all"
          },
          max_body_chars: { type: "integer", description: "单个正文最大返回字符数（默认 8000，最大 100000）", default: 8000 },
          body_offset: { type: "integer", description: "正文字符偏移量（用于查看被截断的后续内容）", default: 0 },
          body_grep: { type: "string", description: "在正文内按关键字筛选匹配行/上下文片段（不区分大小写）" },
          json_path: { type: "string", description: "提取 JSON 路径（如 $.data.items[0]）；section=request 时作用于请求体，其余作用于响应体" },
          ws_offset: { type: "integer", description: "WebSocket 帧偏移量（默认 0）", default: 0 },
          ws_limit: { type: "integer", description: "WebSocket 帧条数（默认 20，最大 200）", default: 20 },
          include_secrets: { type: "boolean", description: "是否返回未脱敏原文（需 --allow-secrets）", default: false }
        },
        required: ["flow_id"],
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const dev = store.resolveSingle(args.device);
      const flow = await clientFor(dev, config.timeoutMs).getFlowDetail(args.flow_id, { decode: true });
      const section = args.section || "all";
      const maxChars = clampInt(args.max_body_chars, 8000, 200, 100_000);
      const offset = clampInt(args.body_offset, 0, 0, 10_000_000);
      const grep = args.body_grep ? String(args.body_grep) : "";
      const jsonPath = args.json_path ? String(args.json_path) : "";

      const reqCt = getHeaderValue(flow.req_headers, "content-type");
      const resCt = flow.content_type || getHeaderValue(flow.res_headers, "content-type");
      const wsFrames = Array.isArray(flow.ws_frames) ? flow.ws_frames : [];

      const out = {
        device_id: dev.deviceId,
        device_name: displayName(dev),
        redacted: redact,
        id: flow.id,
        uid: flow.uid,
        method: flow.method,
        url: redact ? redactUrl(flow.url) : flow.url,
        host: flow.host,
        path: redact ? redactUrl(flow.path) : flow.path,
        protocol: flow.protocol,
        status: flow.status,
        remote_addr: flow.remote_addr || "",
        content_type: resCt,
        req_size: flow.req_size ?? 0,
        res_size: flow.res_size ?? 0,
        duration_ms: flow.duration_ms ?? 0,
        timestamp_ms: flow.timestamp_ms ?? 0,
        ws_frame_count: wsFrames.length
      };
      if (flow.error) out.error = flow.error;
      if (flow.rewritten) out.rewritten = true;
      if (flow.matched_rule) out.matched_rule = flow.matched_rule;
      if (flow.marker) out.marker = flow.marker;
      if (flow.comment) out.comment = flow.comment;

      if (section === "all" || section === "headers" || section === "request") {
        out.req_headers = redact ? redactHeaders(flow.req_headers) : flow.req_headers || [];
      }
      if (section === "all" || section === "headers" || section === "response") {
        out.res_headers = redact ? redactHeaders(flow.res_headers) : flow.res_headers || [];
      }
      if (section === "all" || section === "request") {
        const decReq = flow.decoded_req_preview;
        const reqText = decReq?.json ? decReq.json : flow.req_body_text;
        const reqEffectiveCt = decReq?.json ? "application/json" : reqCt;
        out.req_body = formatBodySection({
          text: reqText,
          base64: flow.req_body_base64,
          isBinary: flow.req_is_binary && !decReq?.json,
          sizeBytes: flow.req_size,
          textTruncated: flow.req_text_truncated,
          contentType: reqEffectiveCt,
          redact,
          opts: {
            offset: section === "request" ? offset : 0,
            maxChars,
            grep: section === "request" ? grep : "",
            jsonPath: section === "request" ? jsonPath : ""
          }
        });
        if (decReq?.format) {
          out.req_body.decoded_format = decReq.format;
          if (decReq.note) out.req_body.decoded_note = decReq.note;
        }
      }
      if (section === "all" || section === "response") {
        const decRes = flow.decoded_res_preview;
        const resText = decRes?.json ? decRes.json : flow.res_body_text;
        const resEffectiveCt = decRes?.json ? "application/json" : resCt;
        out.res_body = formatBodySection({
          text: resText,
          base64: flow.res_body_base64,
          isBinary: flow.res_is_binary && !decRes?.json,
          sizeBytes: flow.res_size,
          textTruncated: flow.res_text_truncated,
          contentType: resEffectiveCt,
          redact,
          opts: { offset, maxChars, grep, jsonPath }
        });
        if (decRes?.format) {
          out.res_body.decoded_format = decRes.format;
          if (decRes.note) out.res_body.decoded_note = decRes.note;
        }
      }
      if ((section === "all" && wsFrames.length > 0) || section === "websocket") {
        const wsOffset = clampInt(args.ws_offset, 0, 0, 1_000_000);
        const wsLimit = clampInt(args.ws_limit, section === "websocket" ? 30 : 20, 1, 200);
        out.ws_frames = wsFrames.slice(wsOffset, wsOffset + wsLimit).map((fr) => {
          const payload = redact ? redactBodyText(fr.payload_text || "", "") : String(fr.payload_text || "");
          const sliced = sliceText(payload, { maxChars: Math.min(maxChars, 2000) });
          return {
            id: fr.id,
            direction: fr.direction,
            opcode: fr.opcode,
            size: fr.size,
            timestamp_ms: fr.timestamp_ms,
            payload_text: sliced.text,
            truncated: sliced.truncated
          };
        });
        out.ws_has_more = wsOffset + out.ws_frames.length < wsFrames.length;
      }
      return out;
    }
  );

  server.registerTool(
    {
      name: "diff_flows",
      description:
        "对比两条抓包记录的差异（支持跨设备）：方法/URL/Query/状态码/耗时/标头与 JSON 结构化或文本正文差异。默认在脱敏后对比，并忽略 date/etag/trace-id 等噪声头。",
      inputSchema: {
        type: "object",
        properties: {
          left: {
            type: "object",
            properties: {
              device: { type: "string" },
              flow_id: { type: "integer" }
            },
            required: ["flow_id"],
            additionalProperties: false
          },
          right: {
            type: "object",
            properties: {
              device: { type: "string" },
              flow_id: { type: "integer" }
            },
            required: ["flow_id"],
            additionalProperties: false
          },
          include_volatile_headers: { type: "boolean", default: false },
          include_secrets: { type: "boolean", default: false }
        },
        required: ["left", "right"],
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const leftDev = store.resolveSingle(args.left?.device);
      const rightDev = store.resolveSingle(args.right?.device);
      const [leftFlow, rightFlow] = await Promise.all([
        clientFor(leftDev, config.timeoutMs).getFlowDetail(args.left.flow_id),
        clientFor(rightDev, config.timeoutMs).getFlowDetail(args.right.flow_id)
      ]);
      return {
        left: { device_id: leftDev.deviceId, device_name: displayName(leftDev), flow_id: leftFlow.id },
        right: { device_id: rightDev.deviceId, device_name: displayName(rightDev), flow_id: rightFlow.id },
        ...diffFlowDetails(leftFlow, rightFlow, {
          redact,
          includeVolatileHeaders: Boolean(args.include_volatile_headers)
        })
      };
    }
  );

  server.registerTool(
    {
      name: "list_rules",
      description: "查看重写规则（rewrite/map_local/map_remote）、断点规则及当前等待放行的断点。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 查询全部设备' },
          kind: { type: "string", enum: ["all", "rewrite", "breakpoint", "pending"], default: "all" },
          include_secrets: { type: "boolean", description: "是否关闭待处理断点脱敏（需 --allow-secrets）", default: false }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const redact = shouldRedact(args, config);
      const kind = args.kind || "all";
      const devices = store.resolveMany(args.device);
      const results = [];
      const errors = [];

      await Promise.all(
        devices.map(async (dev) => {
          const client = clientFor(dev, config.timeoutMs);
          try {
            const entry = { device_id: dev.deviceId, device_name: displayName(dev) };
            const tasks = [];
            if (kind === "all" || kind === "rewrite") {
              tasks.push(client.getRewriteRules().then((r) => (entry.rewrite_rules = r.rules || [])));
            }
            if (kind === "all" || kind === "breakpoint") {
              tasks.push(client.getBreakpointRules().then((r) => (entry.breakpoint_rules = r.rules || [])));
            }
            if (kind === "all" || kind === "pending") {
              tasks.push(
                client.getPendingBreakpoints().then((r) => {
                  entry.pending_breakpoints = (r.pending || []).map((p) => {
                    const ct = getHeaderValue(p.headers, "content-type");
                    const body = redact ? redactBodyText(p.body_text || "", ct) : String(p.body_text || "");
                    const sliced = sliceText(body, { maxChars: 4000 });
                    return {
                      id: p.id,
                      phase: p.phase,
                      method: p.method,
                      url: redact ? redactUrl(p.url) : p.url,
                      status: p.status,
                      headers: redact ? redactHeaders(p.headers) : p.headers || [],
                      body_text: sliced.text,
                      body_truncated: sliced.truncated,
                      created_at_ms: p.created_at_ms
                    };
                  });
                })
              );
            }
            await Promise.all(tasks);
            results.push(entry);
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );

      if (!results.length && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }
      return { redacted: redact, devices: results, ...(errors.length ? { errors } : {}) };
    }
  );

  server.registerTool(
    {
      name: "list_sessions",
      description: "列出手机上已归档的历史抓包会话（名称、备注、条数、体积与时间）。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 查询全部设备' }
        },
        additionalProperties: false
      },
      annotations: READ_ONLY
    },
    async (args) => {
      const devices = store.resolveMany(args.device);
      const items = [];
      const errors = [];
      await Promise.all(
        devices.map(async (dev) => {
          try {
            const res = await clientFor(dev, config.timeoutMs).listSessions();
            items.push({
              device_id: dev.deviceId,
              device_name: displayName(dev),
              sessions: res.sessions || []
            });
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );
      if (!items.length && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }
      return { devices: items, ...(errors.length ? { errors } : {}) };
    }
  );

  server.registerTool(
    {
      name: "export_har",
      description:
        "导出 HAR 1.2 文件到本地导出目录（默认 ~/.skynet/exports）并返回文件路径，避免把大体积 HAR 塞入上下文。默认开启脱敏。",
      inputSchema: {
        type: "object",
        properties: {
          device: { type: "string", description: '设备 ID/别名/名称，省略或传 "all" 合并导出全部设备' },
          flow_ids: {
            type: "array",
            items: { type: "integer" },
            description: "仅导出指定流量 ID（需配合单设备使用）"
          },
          filename: { type: "string", description: "可选文件名（自动限制在导出目录内，避免路径穿越）" },
          redact: { type: "boolean", description: "是否脱敏敏感 Header 与 Query（默认 true；false 需 --allow-secrets）", default: true }
        },
        additionalProperties: false
      },
      annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false }
    },
    async (args) => {
      const redact = args.redact !== false;
      if (!redact && !config.allowSecrets) {
        throw new Error("当前服务未启用 --allow-secrets，禁止导出未脱敏 HAR（redact=false）。");
      }
      const devices = store.resolveMany(args.device);
      const flowIds = Array.isArray(args.flow_ids) ? args.flow_ids.map(Number).filter(Number.isFinite) : [];
      if (flowIds.length && devices.length > 1) {
        throw new Error("指定 flow_ids 导出时请先通过 device 指定具体一台设备。");
      }

      const entries = [];
      const errors = [];
      let template = null;

      await Promise.all(
        devices.map(async (dev) => {
          const client = clientFor(dev, config.timeoutMs);
          try {
            let raw;
            if (flowIds.length) {
              const idSet = new Set(flowIds);
              const listRes = await client.filterFlows({});
              const refs = (listRes.flows || [])
                .filter((f) => idSet.has(f.id))
                .map((f) => ({ id: f.id, timestamp_ms: f.timestamp_ms }));
              if (!refs.length) throw new Error(`未找到匹配的 flow_ids: ${flowIds.join(", ")}`);
              raw = await client.exportSelectedHar(refs, redact);
            } else {
              raw = await client.exportAllHar(redact);
            }
            const parsed = JSON.parse(raw);
            if (!template) template = parsed;
            for (const entry of parsed?.log?.entries || []) {
              entries.push({ ...entry, _skynet_device: displayName(dev), _skynet_device_id: dev.deviceId });
            }
          } catch (err) {
            errors.push(formatDeviceError(dev, err));
          }
        })
      );

      if (!template && errors.length) {
        throw new Error(errors.map((e) => e.error).join(" | "));
      }

      entries.sort((a, b) => String(a.startedDateTime || "").localeCompare(String(b.startedDateTime || "")));
      const mergedHar = {
        log: {
          version: template?.log?.version || "1.2",
          creator: template?.log?.creator || { name: "SkyNet", version: "0.1.0" },
          entries
        }
      };

      mkdirSync(config.exportDir, { recursive: true, mode: 0o700 });
      const stamp = new Date().toISOString().replace(/[:.]/g, "-");
      const fileName = sanitizeFilename(args.filename, `skynet-${stamp}.har`);
      const outPath = join(config.exportDir, fileName);
      const serialized = JSON.stringify(mergedHar, null, 2);
      writeFileSync(outPath, serialized, { encoding: "utf8", mode: 0o600 });

      return {
        ok: true,
        path: outPath,
        redacted: redact,
        entry_count: entries.length,
        bytes: Buffer.byteLength(serialized, "utf8"),
        ...(errors.length ? { errors } : {})
      };
    }
  );

  // ---------------- 3. Gated replay tool ----------------

  if (config.enableReplay || config.enableWrite) {
    server.registerTool(
      {
        name: "replay_request",
        description:
          "从手机端真实重放一条 HTTP/HTTPS 请求（需 --enable-replay 或 --enable-write）。支持通过 from_flow_id 克隆已有请求并仅覆盖部分字段（内部保留原始凭据而不暴露给模型）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string", description: "目标设备 ID/别名/名称（单设备时可省略）" },
            from_flow_id: { type: "integer", description: "基于已有流量 ID 克隆请求" },
            method: { type: "string", description: "HTTP 方法（未传 from_flow_id 时必填）" },
            url: { type: "string", description: "完整 URL（未传 from_flow_id 时必填）" },
            set_headers: {
              type: "object",
              description: "新增或覆盖的请求头（键值对，大小写不敏感覆盖）",
              additionalProperties: { type: "string" }
            },
            remove_headers: {
              type: "array",
              items: { type: "string" },
              description: "要移除的请求头名称列表"
            },
            body: { type: "string", description: "UTF-8 请求体文本（会覆盖克隆的请求体）" },
            body_base64: { type: "string", description: "Base64 编码请求体（优先于 body）" },
            max_body_chars: { type: "integer", default: 8000 },
            include_secrets: { type: "boolean", default: false }
          },
          additionalProperties: false
        },
        annotations: REPLAY_HINT
      },
      async (args) => {
        const redact = shouldRedact(args, config);
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);

        let method = "";
        let url = "";
        let headers = [];
        let bodyBase64 = "";

        if (args.from_flow_id !== undefined) {
          const orig = await client.getFlowDetail(args.from_flow_id);
          method = orig.method || "GET";
          url = orig.url || "";
          headers = toHeaderPairs(orig.req_headers);
          bodyBase64 = orig.req_body_base64 || Buffer.from(orig.req_body_text || "", "utf8").toString("base64");
        }

        if (args.method) method = String(args.method).toUpperCase();
        if (args.url) url = String(args.url).trim();
        if (!method || !url) {
          throw new Error("请提供 method 和 url，或指定 from_flow_id 进行克隆重放。");
        }

        const removeSet = new Set(
          (Array.isArray(args.remove_headers) ? args.remove_headers : []).map((h) => String(h).toLowerCase())
        );
        const bodyOverridden = args.body_base64 !== undefined || args.body !== undefined;
        if (bodyOverridden) removeSet.add("content-length");
        if (args.url) removeSet.add("host");

        const setPairs = toHeaderPairs(args.set_headers);
        for (const [k] of setPairs) removeSet.add(k.toLowerCase());
        headers = headers.filter(([k]) => !removeSet.has(k.toLowerCase()));
        headers.push(...setPairs);

        if (args.body_base64 !== undefined) {
          bodyBase64 = String(args.body_base64);
        } else if (args.body !== undefined) {
          bodyBase64 = Buffer.from(String(args.body), "utf8").toString("base64");
        }

        const res = await client.replay({ method, url, headers, body_base64: bodyBase64 });
        const resCt = getHeaderValue(res.res_headers, "content-type");
        return {
          device_id: dev.deviceId,
          device_name: displayName(dev),
          redacted: redact,
          request: { method, url: redact ? redactUrl(url) : url },
          ok: Boolean(res.ok),
          status: res.status ?? 0,
          duration_ms: res.duration_ms ?? 0,
          ...(res.error ? { error: res.error } : {}),
          res_headers: redact ? redactHeaders(res.res_headers) : res.res_headers || [],
          res_body: formatBodySection({
            text: res.res_body_text,
            base64: res.res_body_base64,
            isBinary: false,
            sizeBytes: Buffer.byteLength(res.res_body_text || "", "utf8"),
            textTruncated: false,
            contentType: resCt,
            redact,
            opts: { offset: 0, maxChars: clampInt(args.max_body_chars, 8000, 200, 100_000) }
          })
        };
      }
    );
  }

  // ---------------- 4. Gated write tools ----------------

  if (config.enableWrite) {
    server.registerTool(
      {
        name: "set_capture",
        description: "修改抓包配置或启停抓包（需 --enable-write）。支持直接传 target_packages 自动解析为 UID。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            capturing: { type: "boolean", description: "true 开始抓包，false 停止抓包" },
            mode: { type: "string", enum: ["whitelist", "blacklist", "all"] },
            target_uids: { type: "array", items: { type: "integer" } },
            target_packages: { type: "array", items: { type: "string" }, description: "包名列表，自动解析为 target_uids" },
            bypass_hosts: { type: "array", items: { type: "string" } },
            block_quic: { type: "boolean" },
            port_mode: { type: "string", enum: ["standard", "custom", "all"] },
            custom_ports: { type: "array", items: { type: "integer" } }
          },
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        const payload = {};
        if (args.mode !== undefined) payload.mode = args.mode;
        if (args.bypass_hosts !== undefined) payload.bypassHosts = args.bypass_hosts;
        if (args.block_quic !== undefined) payload.blockQuic = Boolean(args.block_quic);
        if (args.port_mode !== undefined) payload.portMode = args.port_mode;
        if (args.custom_ports !== undefined) payload.customPorts = args.custom_ports;
        if (args.capturing !== undefined) payload.capturing = Boolean(args.capturing);

        if (Array.isArray(args.target_packages)) {
          const appsRes = await client.listApps(true);
          const byPkg = new Map((appsRes.apps || []).map((a) => [a.packageName, a.uid]));
          const missing = [];
          const resolved = [];
          for (const pkg of args.target_packages) {
            if (byPkg.has(pkg)) resolved.push(byPkg.get(pkg));
            else missing.push(pkg);
          }
          if (missing.length) {
            throw new Error(`设备上未找到以下包名: ${missing.join(", ")}`);
          }
          payload.targetUids = resolved;
        } else if (Array.isArray(args.target_uids)) {
          payload.targetUids = args.target_uids;
        }

        const updated = await client.updateCapture(payload);
        return { device_id: dev.deviceId, device_name: displayName(dev), ...updated };
      }
    );

    server.registerTool(
      {
        name: "manage_rewrite_rule",
        description:
          "新增、更新、启停或删除重写规则（rewrite_headers / map_local / map_remote，需 --enable-write）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            action: { type: "string", enum: ["upsert", "toggle", "delete"] },
            id: { type: "integer", description: "toggle/delete 必填；upsert 传入时更新已有规则" },
            name: { type: "string" },
            enabled: { type: "boolean", default: true },
            url_pattern: { type: "string" },
            method: { type: "string", default: "" },
            action_type: { type: "string", enum: ["rewrite_headers", "map_local", "map_remote"], default: "map_local" },
            add_req_headers: { type: "array", items: { type: "array", items: { type: "string" } } },
            add_res_headers: { type: "array", items: { type: "array", items: { type: "string" } } },
            remove_req_headers: { type: "array", items: { type: "string" } },
            remove_res_headers: { type: "array", items: { type: "string" } },
            mock_status: { type: "integer", default: 200 },
            mock_content_type: { type: "string", default: "application/json" },
            mock_body: { type: "string", default: "" },
            map_remote_url: { type: "string", default: "" },
            res_body_replace_from: { type: "string", default: "" },
            res_body_replace_to: { type: "string", default: "" },
            delay_ms: { type: "integer", default: 0 }
          },
          required: ["action"],
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        if (args.action === "toggle") {
          if (args.id === undefined) throw new Error("toggle 需要 id");
          return await client.toggleRewriteRule(args.id);
        }
        if (args.action === "delete") {
          if (args.id === undefined) throw new Error("delete 需要 id");
          return await client.deleteRewriteRule(args.id);
        }
        if (!args.name || !args.url_pattern) {
          throw new Error("upsert 需要 name 和 url_pattern");
        }
        const payload = {
          ...(args.id !== undefined ? { id: args.id } : {}),
          name: args.name,
          enabled: args.enabled !== false,
          url_pattern: args.url_pattern,
          method: args.method || "",
          action_type: args.action_type || "map_local",
          add_req_headers: args.add_req_headers || [],
          add_res_headers: args.add_res_headers || [],
          remove_req_headers: args.remove_req_headers || [],
          remove_res_headers: args.remove_res_headers || [],
          mock_status: args.mock_status ?? 200,
          mock_content_type: args.mock_content_type || "application/json",
          mock_body: args.mock_body || "",
          map_remote_url: args.map_remote_url || "",
          res_body_replace_from: args.res_body_replace_from || "",
          res_body_replace_to: args.res_body_replace_to || "",
          delay_ms: Math.max(Number(args.delay_ms) || 0, 0)
        };
        return await client.upsertRewriteRule(payload);
      }
    );

    server.registerTool(
      {
        name: "manage_breakpoint",
        description:
          "管理断点规则或放行/中止待处理断点（需 --enable-write）。resolve 时未传入的 status/headers/body_text 会自动保留原始报文，不会清空。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            action: { type: "string", enum: ["upsert_rule", "toggle_rule", "delete_rule", "resolve"] },
            id: { type: "integer", description: "规则 ID（或 resolve 时的待处理断点 ID）" },
            name: { type: "string" },
            enabled: { type: "boolean", default: true },
            url_pattern: { type: "string" },
            method: { type: "string", default: "" },
            phase: { type: "string", enum: ["request", "response", "both"], default: "request" },
            decision: { type: "string", enum: ["continue", "abort"], default: "continue" },
            status: { type: "integer" },
            headers: { type: "array", items: { type: "array", items: { type: "string" } } },
            body_text: { type: "string" }
          },
          required: ["action"],
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        if (args.action === "toggle_rule") {
          if (args.id === undefined) throw new Error("toggle_rule 需要 id");
          return await client.toggleBreakpointRule(args.id);
        }
        if (args.action === "delete_rule") {
          if (args.id === undefined) throw new Error("delete_rule 需要 id");
          return await client.deleteBreakpointRule(args.id);
        }
        if (args.action === "upsert_rule") {
          if (!args.name || !args.url_pattern) throw new Error("upsert_rule 需要 name 和 url_pattern");
          return await client.upsertBreakpointRule({
            ...(args.id !== undefined ? { id: args.id } : {}),
            name: args.name,
            enabled: args.enabled !== false,
            url_pattern: args.url_pattern,
            method: args.method || "",
            phase: args.phase || "request"
          });
        }
        // resolve pending breakpoint while preserving original payload unless explicitly overridden.
        if (args.id === undefined) throw new Error("resolve 需要待处理断点 id");
        const decision = args.decision === "abort" ? "abort" : "continue";
        let orig = null;
        if (
          decision === "continue" &&
          (args.status === undefined || args.headers === undefined || args.body_text === undefined)
        ) {
          const pendingRes = await client.getPendingBreakpoints();
          orig = (pendingRes.pending || []).find((p) => Number(p.id) === Number(args.id)) || null;
          if (!orig) throw new Error(`未找到待处理断点 #${args.id}（可能已超时自动放行）`);
        }
        return await client.resolveBreakpoint(args.id, {
          action: decision,
          status: args.status !== undefined ? args.status : orig?.status ?? 200,
          headers: args.headers !== undefined ? toHeaderPairs(args.headers) : orig?.headers ?? [],
          body_text: args.body_text !== undefined ? args.body_text : orig?.body_text ?? ""
        });
      }
    );

    server.registerTool(
      {
        name: "configure_network",
        description:
          "配置上游代理（HTTP CONNECT / SOCKS5）、自定义 Hosts 映射、忽略上游自签名 TLS 证书，或清除自动放行域名（需 --enable-write）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            upstream_proxy: {
              type: "object",
              properties: {
                enabled: { type: "boolean" },
                scheme: { type: "string", enum: ["http", "socks5"] },
                host: { type: "string" },
                port: { type: "integer" },
                username: { type: "string" },
                password: { type: "string" }
              },
              additionalProperties: false
            },
            host_mappings: {
              type: "array",
              items: {
                type: "object",
                properties: {
                  host: { type: "string" },
                  target: { type: "string" },
                  port: { type: "integer" }
                },
                required: ["host", "target"],
                additionalProperties: false
              }
            },
            host_mappings_text: { type: "string" },
            ignore_upstream_tls_errors: { type: "boolean" },
            clear_auto_bypass: { type: "boolean", description: "清除本次会话因证书拒绝自动放行的域名列表" }
          },
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        let clearedAutoBypass = null;
        if (args.clear_auto_bypass) {
          clearedAutoBypass = await client.clearAutoBypass();
        }
        const netPayload = {};
        if (args.upstream_proxy !== undefined) netPayload.upstreamProxy = args.upstream_proxy;
        if (args.host_mappings !== undefined) netPayload.hostMappings = args.host_mappings;
        if (args.host_mappings_text !== undefined) netPayload.hostMappingsText = args.host_mappings_text;
        if (args.ignore_upstream_tls_errors !== undefined) {
          netPayload.ignoreUpstreamTlsErrors = Boolean(args.ignore_upstream_tls_errors);
        }
        const updated = Object.keys(netPayload).length ? await client.updateNetworkConfig(netPayload) : await client.getNetworkConfig();
        const safe = updated?.upstreamProxy?.password
          ? { ...updated, upstreamProxy: { ...updated.upstreamProxy, password: "[REDACTED]" } }
          : updated;
        return {
          device_id: dev.deviceId,
          device_name: displayName(dev),
          network_config: safe,
          ...(clearedAutoBypass ? { auto_bypass_cleared: clearedAutoBypass } : {})
        };
      }
    );

    server.registerTool(
      {
        name: "annotate_flow",
        description: "为指定流量添加或清除星标与备注（实时同步到手机 App 与 Web 控制台，需 --enable-write）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            flow_id: { type: "integer" },
            marked: { type: "boolean", default: false },
            comment: { type: "string", default: "" }
          },
          required: ["flow_id"],
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        const detail = await client.getFlowDetail(args.flow_id, { decode: false });
        const saved = await client.setAnnotation({
          id: detail.id,
          timestampMs: detail.timestamp_ms || 0,
          marker: args.marked ? ":star:" : "",
          comment: String(args.comment || "").trim()
        });
        return { device_id: dev.deviceId, device_name: displayName(dev), annotation: saved };
      }
    );

    server.registerTool(
      {
        name: "manage_session",
        description: "归档当前抓包会话、加载历史会话、重命名/修改备注或删除历史会话（需 --enable-write）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            action: { type: "string", enum: ["save", "load", "rename", "delete"] },
            session_id: { type: "string", description: "load / rename / delete 必填" },
            name: { type: "string", description: "save / rename 会话名称" },
            note: { type: "string", description: "save / rename 备注" },
            replace: { type: "boolean", description: "load 时是否替换当前流量列表（默认 true）", default: true }
          },
          required: ["action"],
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const client = clientFor(dev, config.timeoutMs);
        if (args.action === "save") {
          const saved = await client.saveSession({ name: args.name || null, note: args.note || null });
          return { device_id: dev.deviceId, device_name: displayName(dev), session: saved };
        }
        if (!args.session_id) throw new Error(`${args.action} 需要 session_id`);
        if (args.action === "load") {
          const loaded = await client.loadSession(args.session_id, args.replace !== false);
          return { device_id: dev.deviceId, device_name: displayName(dev), ...loaded };
        }
        if (args.action === "rename") {
          const updated = await client.updateSession(args.session_id, {
            name: args.name || null,
            note: args.note ?? null
          });
          return { device_id: dev.deviceId, device_name: displayName(dev), session: updated };
        }
        const del = await client.deleteSession(args.session_id);
        return { device_id: dev.deviceId, device_name: displayName(dev), ...del };
      }
    );

    server.registerTool(
      {
        name: "import_har",
        description: "从本地 HAR 1.2 文件导入抓包记录到目标手机，导入后可直接用 search_flows / get_flow_detail / diff_flows 分析（需 --enable-write）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            file_path: { type: "string", description: "本地 .har 文件路径（最大 24 MiB）" },
            replace: { type: "boolean", description: "是否替换目标设备当前流量列表（默认 true）", default: true },
            save_as: { type: "string", description: "可选：同时归档为指定名称的历史会话" }
          },
          required: ["file_path"],
          additionalProperties: false
        },
        annotations: MUTATING
      },
      async (args) => {
        const dev = store.resolveSingle(args.device);
        const p = String(args.file_path || "").trim();
        if (!p) throw new Error("file_path 不能为空");
        const st = statSync(p);
        if (st.size > 24 * 1024 * 1024) throw new Error("HAR 文件不能超过 24 MiB");
        const harText = readFileSync(p, "utf8");
        const res = await clientFor(dev, config.timeoutMs).importHar(harText, {
          replace: args.replace !== false,
          saveAs: args.save_as ? String(args.save_as).trim() : ""
        });
        return { device_id: dev.deviceId, device_name: displayName(dev), ...res };
      }
    );

    server.registerTool(
      {
        name: "clear_flows",
        description: "清空指定设备上的全部已抓取流量（需 --enable-write 且必须传 confirm: true）。",
        inputSchema: {
          type: "object",
          properties: {
            device: { type: "string" },
            confirm: { type: "boolean", description: "必须设为 true 才会执行清空" }
          },
          required: ["confirm"],
          additionalProperties: false
        },
        annotations: DESTRUCTIVE
      },
      async (args) => {
        if (args.confirm !== true) {
          throw new Error("为防止误清空流量，必须显式传入 confirm: true。");
        }
        const dev = store.resolveSingle(args.device);
        const res = await clientFor(dev, config.timeoutMs).clearFlows();
        return { device_id: dev.deviceId, device_name: displayName(dev), ...res };
      }
    );
  }
}

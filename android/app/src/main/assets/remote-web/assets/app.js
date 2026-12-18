const API = "/remote-api/v1";
const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

function createDefaultFilter() {
  return {
    query: "",
    bodyQuery: "",
    reqBodyQuery: "",
    resBodyQuery: "",
    headerQuery: "",
    useRegex: false,
    invertMatch: false,
    hideAssets: false,
    onlyRewritten: false,
    onlyMarked: false,
    methods: [],
    statusGroups: [],
    contentCategories: [],
    protocolFilter: "ALL",
    minDurationMs: 0,
    minResponseBytes: 0,
    focusHosts: [],
    excludeHosts: [],
    selectedAppUids: [],
  };
}

const BUILT_IN_PRESETS = [
  { id: "builtin_api_json", name: "仅看 API (JSON / 去静态)", hideAssets: true, contentCategories: ["JSON"], builtIn: true },
  { id: "builtin_errors", name: "异常请求 (4xx / 5xx / ERR)", statusGroups: ["4xx", "5xx", "err"], builtIn: true },
  { id: "builtin_slow", name: "慢接口 (≥500ms)", hideAssets: true, minDurationMs: 500, builtIn: true },
  { id: "builtin_ws", name: "WebSocket 流量", protocolFilter: "WS", builtIn: true },
  { id: "builtin_large", name: "大响应 (≥100KB)", minResponseBytes: 100 * 1024, builtIn: true },
];

const CONTENT_CATEGORIES = [
  ["JSON", "JSON"],
  ["HTML_XML", "HTML/XML"],
  ["JS_CSS", "JS/CSS"],
  ["IMAGE", "图片"],
  ["MEDIA", "音视频"],
  ["TEXT", "文本"],
  ["BINARY", "二进制"],
  ["WS", "WS"],
];

const PROTOCOL_FILTERS = [
  ["ALL", "全部协议"],
  ["HTTPS", "HTTPS"],
  ["HTTP", "HTTP"],
  ["WS", "WS/WSS"],
];

const SYNTAX_HELP_ITEMS = [
  ["~m <方法>", "按请求方法匹配", "~m POST"],
  ["~c <状态码>", "支持单值、分组与区间", "(~c 4xx | ~c 5xx)"],
  ["~d <域名>", "按域名匹配，通配符可用 host:*.example.com", "~d api"],
  ["~u <地址>", "在完整 URL 中匹配", "~u /v1/"],
  ["!~a", "隐藏图片、JS、CSS、字体等静态资源", "!~a"],
  ["~t / ~tq / ~ts", "匹配全部 / 请求 / 响应 Content-Type", "~t json"],
  ["~b / ~bq / ~bs", "搜索全部正文 / 请求体 / 响应体（含 WS 帧）", "~b token"],
  ["~h / ~hq / ~hs", "搜索全部标头 / 请求头 / 响应头", "~hq authorization"],
  ["~e", "仅看报错的请求", "~e"],
  ["~q / ~s", "尚无响应 / 已有响应", "~s"],
  ["~http / ~websocket", "HTTP 请求 / WebSocket 会话", "~websocket"],
  ["~rw", "命中重写 / Mock 规则", "~rw"],
  ["~marked / ~comment", "已星标 / 按备注搜索（与手机同步）", "~marked"],
  ["~dur >500", "按耗时过滤（支持 > >= < <=）", "~dur >500"],
  ["~size >50k", "按响应大小过滤（支持 b / k / m）", "~size >50k"],
  ["~app <名称>", "按应用名 / 包名 / UID 过滤", "~app "],
  ["-关键词", "快速排除不需要的内容", "-log -metrics"],
  ["组合逻辑", "空格/& 表示且，| 表示或，! 表示非，支持 ()", "(~m POST | ~m PUT) & !~a"],
];

const DEVICE_COLORS = ["#38bdf8", "#34d399", "#a78bfa", "#fbbf24", "#f472b6", "#fb923c", "#2dd4bf", "#818cf8"];

const state = {
  page: "capture",
  viewMode: sessionStorage.getItem("skynet_view_mode") || "single", // single | all
  theme: document.documentElement.dataset.theme || "dark",
  token: sessionStorage.getItem("skynet_token") || "",
  deviceId: sessionStorage.getItem("skynet_device_id") || "",
  deviceName: sessionStorage.getItem("skynet_device_name") || "",
  address: sessionStorage.getItem("skynet_base_url") || location.origin,
  baseUrl: sessionStorage.getItem("skynet_base_url") || location.origin,
  appVersion: "",
  online: true,

  // Multi-device runtime & per-scope state
  deviceRuntime: new Map(), // deviceId -> { status, capture, appMap, appsLoaded, rulesCount, lastError, lastChecked }
  includedDeviceIds: null, // null = include all saved devices; Set<string> = explicit subset in "all" mode
  filtersByScope: new Map(), // deviceId | "__all__" -> filter object
  viewGeneration: 0,
  multiHealthCounter: 0,

  // Capture & flows
  capture: {},
  flows: [],
  totalFlows: 0,
  flowsSig: "",
  topHosts: [],
  capturedApps: [],
  syntaxWarning: "",
  savedPresets: [],
  filter: createDefaultFilter(),
  selectedFlows: new Set(), // "${deviceId}::${id}::${timestamp_ms}"
  sortBy: "newest",
  searchTimer: null,

  // Inspector
  activeFlowRef: null, // { deviceId, id }
  activeFlowDetail: null,
  inspectorLoading: false,
  inspectorTab: "overview", // overview | request | response | ws
  bodyPretty: true,
  bodyWrap: true,
  bodyFind: "",
  inspectorWidth: Number(localStorage.getItem("skynet_inspector_width")) || 460,

  // Rules & breakpoints
  ruleTab: "rewrite", // rewrite | breakpoint | pending
  ruleQuery: "",
  rules: [],
  breakpoints: [],
  pending: [],

  // Apps
  apps: [],
  appsLoadedForDevice: "",
  appMap: new Map(),
  appIconUrls: new Map(), // "${deviceId}::${packageName}" -> objectURL | "miss"
  appIconInFlight: new Set(),
  appIconObserver: null,
  showSystem: false,
  appFilterTab: "all", // all | selected | user
  appQuery: "",
  appModeDraft: "whitelist",
  selectedAppUids: new Set(),
  savedAppMode: "whitelist",
  savedAppUids: new Set(),

  // Polling
  pollingPaused: false,
  pollingInFlight: false,
  pollTimer: null,
  tickTimer: null,
  shellMounted: false,
  mountedPage: "",
};

/* ==================== ICONS ==================== */
const ICONS = {
  radar: `<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3"/><path d="M12 12l6.4-6.4"/>`,
  activity: `<polyline points="22 12 18 12 15 21 9 3 6 12 2 12"/>`,
  sliders: `<line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="2" y1="14" x2="6" y2="14"/><line x1="10" y1="8" x2="14" y2="8"/><line x1="18" y1="16" x2="22" y2="16"/>`,
  grid: `<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/>`,
  play: `<polygon points="6 3 20 12 6 21 6 3" fill="currentColor" stroke="none"/>`,
  square: `<rect x="5" y="5" width="14" height="14" rx="2" fill="currentColor" stroke="none"/>`,
  pause: `<rect x="6" y="4" width="4" height="16" rx="1" fill="currentColor" stroke="none"/><rect x="14" y="4" width="4" height="16" rx="1" fill="currentColor" stroke="none"/>`,
  refresh: `<path d="M21 12a9 9 0 1 1-2.64-6.36"/><polyline points="21 3 21 9 15 9"/>`,
  download: `<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>`,
  trash: `<polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/><path d="M10 11v6"/><path d="M14 11v6"/><path d="M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/>`,
  copy: `<rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>`,
  check: `<polyline points="20 6 9 17 4 12"/>`,
  search: `<circle cx="11" cy="11" r="7"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>`,
  plus: `<line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>`,
  x: `<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>`,
  sun: `<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/>`,
  moon: `<path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/>`,
  settings: `<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.85 1 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/>`,
  send: `<line x1="22" y1="2" x2="11" y2="13"/><polygon points="22 2 15 22 11 13 2 9 22 2"/>`,
  terminal: `<polyline points="4 17 10 11 4 5"/><line x1="12" y1="19" x2="20" y2="19"/>`,
  edit: `<path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/><path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>`,
  shield: `<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/>`,
  alert: `<circle cx="12" cy="12" r="10"/><line x1="12" y1="8" x2="12" y2="12"/><line x1="12" y1="16" x2="12.01" y2="16"/>`,
  logout: `<path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><polyline points="16 17 21 12 16 7"/><line x1="21" y1="12" x2="9" y2="12"/>`,
  phone: `<rect x="5" y="2" width="14" height="20" rx="2"/><line x1="12" y1="18" x2="12.01" y2="18"/>`,
  code: `<polyline points="16 18 22 12 16 6"/><polyline points="8 6 2 12 8 18"/>`,
  power: `<path d="M18.36 6.64a9 9 0 1 1-12.73 0"/><line x1="12" y1="2" x2="12" y2="12"/>`,
  zap: `<polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2"/>`,
  filter: `<polygon points="22 3 2 3 10 12.46 10 19 14 21 14 12.46 22 3"/>`,
  bookmark: `<path d="M19 21l-7-5-7 5V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z"/>`,
  help: `<circle cx="12" cy="12" r="10"/><path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3"/><line x1="12" y1="17" x2="12.01" y2="17"/>`,
  target: `<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="5"/><circle cx="12" cy="12" r="1.5"/>`,
  eyeOff: `<path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94"/><path d="M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19"/><line x1="1" y1="1" x2="23" y2="23"/>`,
  layers: `<polygon points="12 2 2 7 12 12 22 7 12 2"/><polyline points="2 17 12 22 22 17"/><polyline points="2 12 12 17 22 12"/>`,
  share: `<circle cx="18" cy="5" r="3"/><circle cx="6" cy="12" r="3"/><circle cx="18" cy="19" r="3"/><line x1="8.59" y1="13.51" x2="15.42" y2="17.49"/><line x1="15.41" y1="6.51" x2="8.59" y2="10.49"/>`,
};

function icon(name, cls = "") {
  return `<svg class="ico ${cls}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${ICONS[name] || ""}</svg>`;
}

/* ==================== UTILITIES ==================== */
function escapeHtml(value = "") {
  return String(value).replace(/[&<>"']/g, ch => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

function escapeRegExp(str) {
  return str.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function json(value) {
  return JSON.stringify(value);
}

function formatBytes(n = 0) {
  const num = Number(n) || 0;
  if (num < 1024) return `${num} B`;
  if (num < 1048576) return `${(num / 1024).toFixed(1)} KB`;
  return `${(num / 1048576).toFixed(2)} MB`;
}

function formatTime(ms) {
  if (!ms) return "-";
  const d = new Date(ms);
  const pad = (v, len = 2) => String(v).padStart(len, "0");
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

function formatDateTime(ms) {
  if (!ms) return "-";
  const d = new Date(ms);
  return `${d.toLocaleDateString()} ${formatTime(ms)}`;
}

function formatDuration(ms = 0) {
  const n = Number(ms) || 0;
  if (n < 1000) return `${n} ms`;
  return `${(n / 1000).toFixed(2)} s`;
}

function shortContentType(ct = "") {
  const lower = String(ct).toLowerCase().split(";")[0].trim();
  if (!lower) return "";
  if (lower.includes("json")) return "JSON";
  if (lower.includes("html")) return "HTML";
  if (lower.includes("javascript") || lower.includes("ecmascript")) return "JS";
  if (lower.includes("css")) return "CSS";
  if (lower.includes("xml")) return "XML";
  if (lower.startsWith("image/")) return "IMG";
  if (lower.startsWith("video/")) return "VID";
  if (lower.startsWith("audio/")) return "AUD";
  if (lower.includes("protobuf") || lower.includes("grpc")) return "PROTO";
  if (lower.includes("form-urlencoded") || lower.includes("multipart")) return "FORM";
  if (lower.includes("octet-stream")) return "BIN";
  if (lower.startsWith("text/")) return "TXT";
  return lower.split("/").pop().slice(0, 6).toUpperCase();
}

function methodClass(method = "") {
  const m = String(method).toUpperCase();
  if (m === "GET") return "method-get";
  if (m === "POST") return "method-post";
  if (m === "PUT") return "method-put";
  if (m === "PATCH") return "method-patch";
  if (m === "DELETE") return "method-delete";
  return "method-other";
}

function statusClass(flow) {
  if (flow.error) return "status-err";
  const s = Number(flow.status) || 0;
  if (s >= 500) return "status-5xx";
  if (s >= 400) return "status-4xx";
  if (s >= 300) return "status-3xx";
  if (s >= 200) return "status-2xx";
  return "status-pending";
}

function modeLabel(mode) {
  if (mode === "whitelist") return "白名单";
  if (mode === "blacklist") return "黑名单";
  if (mode === "all") return "全局";
  return mode || "白名单";
}

function portModeLabel(mode) {
  if (mode === "standard") return "标准端口";
  if (mode === "custom") return "自定义端口";
  if (mode === "all") return "全部 TCP";
  return mode || "标准端口";
}

function actionTypeLabel(type) {
  if (type === "map_local") return "Map Local";
  if (type === "map_remote") return "Map Remote";
  return "修改请求/响应";
}

function phaseLabel(phase) {
  if (phase === "request") return "请求阶段";
  if (phase === "response") return "响应阶段";
  if (phase === "both") return "请求与响应";
  return phase || "请求阶段";
}

function utf8ToBase64(text) {
  if (!text) return "";
  const bytes = new TextEncoder().encode(text);
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

function base64ToUint8Array(b64) {
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

function parseHeaderLines(value = "") {
  return String(value)
    .split("\n")
    .map(line => {
      const idx = line.indexOf(":");
      return idx > 0 ? [line.slice(0, idx).trim(), line.slice(idx + 1).trim()] : null;
    })
    .filter(pair => pair && pair[0]);
}

function headersToText(headers = []) {
  return (headers || []).map(([k, v]) => `${k}: ${v}`).join("\n");
}

function highlightJson(text) {
  const tokenRe = /("(?:\\u[a-fA-F0-9]{4}|\\[^u]|[^\\"])*"(\s*:)?|\b(?:true|false|null)\b|-?\d+(?:\.\d*)?(?:[eE][+\-]?\d+)?)/g;
  let out = "";
  let last = 0;
  for (const m of text.matchAll(tokenRe)) {
    const idx = m.index ?? 0;
    if (idx > last) out += escapeHtml(text.slice(last, idx));
    const tok = m[0];
    let cls = "json-num";
    if (tok.startsWith('"')) {
      cls = m[2] ? "json-key" : "json-str";
    } else if (tok === "true" || tok === "false") {
      cls = "json-bool";
    } else if (tok === "null") {
      cls = "json-null";
    }
    if (cls === "json-key") {
      const colonIdx = tok.lastIndexOf(":");
      out += `<span class="json-key">${escapeHtml(tok.slice(0, colonIdx))}</span>${escapeHtml(tok.slice(colonIdx))}`;
    } else {
      out += `<span class="${cls}">${escapeHtml(tok)}</span>`;
    }
    last = idx + tok.length;
  }
  if (last < text.length) out += escapeHtml(text.slice(last));
  return out;
}

function tryFormatBody(text, pretty = true) {
  if (!text) return { formatted: "", isJson: false };
  const trimmed = text.trim();
  if (pretty && ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]")))) {
    try {
      const parsed = JSON.parse(trimmed);
      return { formatted: JSON.stringify(parsed, null, 2), isJson: true };
    } catch {
      return { formatted: text, isJson: false };
    }
  }
  return { formatted: text, isJson: false };
}

function highlightSearchHtml(html, query) {
  if (!query) return html;
  const re = new RegExp(`(${escapeRegExp(escapeHtml(query))})`, "gi");
  // Replace only outside HTML tags
  return html.replace(/(<[^>]+>)|([^<]+)/g, (_, tag, text) => {
    if (tag) return tag;
    return text.replace(re, "<mark>$1</mark>");
  });
}

function buildCurlCommand(flow) {
  const sq = s => `'${String(s).replace(/'/g, `'\\''`)}'`;
  const parts = [`curl -X ${flow.method || "GET"} ${sq(flow.url || "")}`];
  const skip = new Set(["content-length", "host", ":authority", ":method", ":path", ":scheme"]);
  for (const [k, v] of flow.req_headers || []) {
    if (!k || skip.has(k.toLowerCase())) continue;
    parts.push(`  -H ${sq(`${k}: ${v}`)}`);
  }
  if (flow.req_body_text) {
    parts.push(`  --data-raw ${sq(flow.req_body_text)}`);
  }
  return parts.join(" \\\n");
}

function parseQueryParams(url = "") {
  try {
    const u = new URL(url);
    return [...u.searchParams.entries()];
  } catch {
    const qIndex = String(url).indexOf("?");
    if (qIndex < 0) return [];
    return [...new URLSearchParams(url.slice(qIndex + 1)).entries()];
  }
}

function avatarColor(seed = "") {
  const palette = ["#0ea5e9", "#6366f1", "#10b981", "#f59e0b", "#ec4899", "#8b5cf6", "#14b8a6", "#f97316"];
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return palette[h % palette.length];
}

function resolveAppName(uid, deviceId = state.deviceId) {
  if (uid === undefined || uid === null || uid < 0) return { label: "-", title: "" };
  const rt = deviceId ? state.deviceRuntime.get(deviceId) : null;
  const info = rt?.appMap?.get(uid) || state.appMap.get(uid);
  if (info) return { label: info.appName || info.packageName, title: `${info.appName}\n${info.packageName} (UID ${uid})` };
  return { label: `UID ${uid}`, title: `UID ${uid}` };
}

async function copyText(text, successMsg = "已复制到剪贴板") {
  try {
    await navigator.clipboard.writeText(text);
    toast(successMsg, "success");
  } catch {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.append(ta);
    ta.select();
    document.execCommand("copy");
    ta.remove();
    toast(successMsg, "success");
  }
}

function toast(message, type = "info") {
  let stack = $(".toast-stack");
  if (!stack) {
    stack = document.createElement("div");
    stack.className = "toast-stack";
    document.body.append(stack);
  }
  const el = document.createElement("div");
  el.className = `toast ${type}`;
  const iconName = type === "success" ? "check" : type === "error" ? "alert" : type === "warn" ? "alert" : "radar";
  el.innerHTML = `${icon(iconName)}<span>${escapeHtml(message)}</span>`;
  stack.append(el);
  while (stack.children.length > 4) stack.firstElementChild.remove();
  setTimeout(() => {
    el.style.opacity = "0";
    el.style.transition = "opacity 0.2s";
    setTimeout(() => el.remove(), 200);
  }, 2800);
}

/* ==================== DEVICES & STORAGE ==================== */
function normalizeDeviceAddress(raw = "") {
  let s = String(raw || "").trim();
  if (!s) return "";
  if (!/^https?:\/\//i.test(s)) s = `http://${s}`;
  try {
    const u = new URL(s);
    if (!u.port) u.port = "18082";
    return u.origin;
  } catch {
    return s.replace(/\/+$/, "");
  }
}

function assignDeviceColor(existingDevices = [], deviceId = "") {
  const used = new Set(existingDevices.map(d => d.color).filter(Boolean));
  const free = DEVICE_COLORS.find(c => !used.has(c));
  if (free) return free;
  let h = 0;
  for (let i = 0; i < deviceId.length; i++) h = (h * 31 + deviceId.charCodeAt(i)) >>> 0;
  return DEVICE_COLORS[h % DEVICE_COLORS.length];
}

function loadDevices() {
  try {
    const raw = JSON.parse(localStorage.getItem("skynet_devices") || "[]");
    if (!Array.isArray(raw)) return [];
    let mutated = false;
    const normalized = raw.map((d, idx) => {
      if (!d.color) {
        mutated = true;
        return { ...d, color: DEVICE_COLORS[idx % DEVICE_COLORS.length] };
      }
      return d;
    });
    if (mutated) localStorage.setItem("skynet_devices", JSON.stringify(normalized));
    return normalized;
  } catch {
    return [];
  }
}

function findDevice(deviceId) {
  if (!deviceId) return null;
  return loadDevices().find(d => d.deviceId === deviceId) || null;
}

function deviceDisplayName(device) {
  if (!device) return "SkyNet 设备";
  return (device.alias || "").trim() || (device.deviceName || "").trim() || "SkyNet 设备";
}

function deviceColor(deviceId) {
  const dev = findDevice(deviceId);
  return dev?.color || DEVICE_COLORS[0];
}

function saveDevice(device) {
  const all = loadDevices();
  const prev = all.find(item => item.deviceId === device.deviceId);
  const others = all.filter(item => item.deviceId !== device.deviceId);
  const merged = {
    alias: "",
    appVersion: "",
    ...prev,
    ...device,
    color: device.color || prev?.color || assignDeviceColor(others, device.deviceId || ""),
    address: normalizeDeviceAddress(device.address || prev?.address || location.origin),
  };
  const next = [merged, ...others].slice(0, 20);
  localStorage.setItem("skynet_devices", JSON.stringify(next));
  return merged;
}

function updateDeviceRecord(deviceId, patch) {
  const all = loadDevices();
  const next = all.map(d => {
    if (d.deviceId !== deviceId) return d;
    const updated = { ...d, ...patch };
    if (patch.address) updated.address = normalizeDeviceAddress(patch.address);
    return updated;
  });
  localStorage.setItem("skynet_devices", JSON.stringify(next));
  if (deviceId === state.deviceId) {
    const cur = next.find(d => d.deviceId === deviceId);
    if (cur) {
      state.deviceName = deviceDisplayName(cur);
      state.address = cur.address;
      state.baseUrl = cur.address;
      if (patch.token !== undefined) state.token = cur.token || "";
      if (patch.appVersion !== undefined) state.appVersion = cur.appVersion || "";
      persistSession();
    }
  }
  return next.find(d => d.deviceId === deviceId) || null;
}

function removeSavedDevice(deviceId) {
  const devices = loadDevices().filter(item => item.deviceId !== deviceId);
  localStorage.setItem("skynet_devices", JSON.stringify(devices));
  state.deviceRuntime.delete(deviceId);
  state.filtersByScope.delete(deviceId);
  if (state.includedDeviceIds) state.includedDeviceIds.delete(deviceId);
}

function getRuntime(deviceId) {
  if (!deviceId) {
    return { status: "offline", capture: {}, appMap: new Map(), appsLoaded: false, rulesCount: 0, lastError: "", lastChecked: 0 };
  }
  let rt = state.deviceRuntime.get(deviceId);
  if (!rt) {
    rt = { status: "connecting", capture: {}, appMap: new Map(), appsLoaded: false, rulesCount: 0, lastError: "", lastChecked: 0 };
    state.deviceRuntime.set(deviceId, rt);
  }
  return rt;
}

function getCurrentDevice() {
  const saved = findDevice(state.deviceId);
  if (saved) return saved;
  return {
    deviceId: state.deviceId,
    deviceName: state.deviceName,
    alias: "",
    color: DEVICE_COLORS[0],
    address: state.baseUrl,
    token: state.token,
    appVersion: state.appVersion,
  };
}

function isAggregatedMode() {
  return state.page === "capture" && state.viewMode === "all" && loadDevices().length >= 2;
}

function getScopeKey() {
  return isAggregatedMode() ? "__all__" : (state.deviceId || "__default__");
}

function saveCurrentScopeFilter() {
  state.filtersByScope.set(getScopeKey(), structuredClone(state.filter));
}

function restoreScopeFilter(scopeKey) {
  const saved = state.filtersByScope.get(scopeKey);
  state.filter = saved ? structuredClone(saved) : createDefaultFilter();
  state.syntaxWarning = "";
}

function getIncludedDevices() {
  const all = loadDevices();
  if (!state.includedDeviceIds) return all;
  return all.filter(d => state.includedDeviceIds.has(d.deviceId));
}

function isDeviceIncluded(deviceId) {
  return !state.includedDeviceIds || state.includedDeviceIds.has(deviceId);
}

function rememberCurrentDevice() {
  if (!state.deviceId) return;
  saveDevice({
    deviceId: state.deviceId,
    deviceName: findDevice(state.deviceId)?.deviceName || state.deviceName,
    address: state.address,
    token: state.token,
    appVersion: state.appVersion,
    lastSeen: Date.now(),
  });
}

function toggleTheme() {
  state.theme = state.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = state.theme;
  localStorage.setItem("skynet_theme", state.theme);
  updateSidebarStatus();
}

/* ==================== API CLIENT ==================== */
async function fetchWithTimeout(url, options = {}, timeoutMs = 8000) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...options, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

async function apiForDevice(device, path, options = {}) {
  const { timeoutMs = 8000, silentAuth = false, ...fetchOpts } = options;
  const headers = { "Content-Type": "application/json", ...(fetchOpts.headers || {}) };
  if (device?.token) headers.Authorization = `Bearer ${device.token}`;
  const rt = device?.deviceId ? getRuntime(device.deviceId) : null;

  let response;
  try {
    response = await fetchWithTimeout(`${device.address}${API}${path}`, { ...fetchOpts, headers }, timeoutMs);
  } catch (err) {
    if (rt) {
      rt.status = "offline";
      rt.lastError = err?.name === "AbortError" ? "请求超时" : "无法连接";
      rt.lastChecked = Date.now();
    }
    if (device?.deviceId === state.deviceId) {
      state.online = false;
      updateSidebarStatus();
      updateDeviceStatusBanner();
    }
    renderSidebarDevices();
    throw new Error(`无法连接到 ${deviceDisplayName(device)}，请检查局域网和桌面 Web 状态`);
  }

  const contentType = response.headers.get("content-type") || "";
  const body = contentType.includes("json") ? await response.json().catch(() => ({})) : await response.text();

  if (!response.ok) {
    if (response.status === 401) {
      if (rt) {
        rt.status = "unauthorized";
        rt.lastError = "会话令牌已失效";
        rt.lastChecked = Date.now();
      }
      if (device?.deviceId) {
        updateDeviceRecord(device.deviceId, { token: "" });
      }
      if (device?.deviceId === state.deviceId) {
        state.token = "";
        sessionStorage.removeItem("skynet_token");
        if (!silentAuth && loadDevices().length <= 1 && state.viewMode !== "all") {
          stopPolling();
          state.shellMounted = false;
          renderPairing("会话令牌已失效，请重新输入手机上的 6 位配对码。");
        } else {
          updateSidebarStatus();
          updateDeviceStatusBanner();
        }
      }
      renderSidebarDevices();
    }
    throw new Error(body?.error || `${response.status} ${response.statusText}`);
  }

  if (rt) {
    rt.status = "online";
    rt.lastError = "";
    rt.lastChecked = Date.now();
  }
  if (device?.deviceId === state.deviceId && !state.online) {
    state.online = true;
    updateSidebarStatus();
    updateDeviceStatusBanner();
  }
  return body;
}

async function api(path, options = {}) {
  return apiForDevice(getCurrentDevice(), path, options);
}

async function probeDeviceInfo(address, token = "", timeoutMs = 2600) {
  const clean = normalizeDeviceAddress(address);
  const headers = token ? { Authorization: `Bearer ${token}` } : {};
  const res = await fetchWithTimeout(`${clean}${API}/device`, { headers }, timeoutMs);
  const val = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(val.error || "无法访问目标设备");
  return { ...val, baseUrl: clean };
}

async function pairAt(baseUrl, code) {
  const cleanBase = normalizeDeviceAddress(baseUrl);
  const device = await probeDeviceInfo(cleanBase, "", 5000);
  const result = await fetchWithTimeout(
    `${cleanBase}${API}/pair`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: json({ code: String(code).trim() }),
    },
    6000
  ).then(async r => {
    const val = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(val.error || "配对码错误或已失效");
    return val;
  });
  return {
    ...result,
    deviceName: result.deviceName || device.deviceName,
    appVersion: device.appVersion || "",
    baseUrl: cleanBase,
  };
}

async function pollAllDevicesStatus() {
  const devices = loadDevices();
  if (!devices.length) return;
  await Promise.allSettled(
    devices.map(async dev => {
      const rt = getRuntime(dev.deviceId);
      if (!dev.token) {
        try {
          const info = await probeDeviceInfo(dev.address, "", 2400);
          rt.status = "unauthorized";
          rt.lastError = "需输入新配对码";
          rt.lastChecked = Date.now();
          if (info.deviceName && info.deviceName !== dev.deviceName) {
            updateDeviceRecord(dev.deviceId, { deviceName: info.deviceName, appVersion: info.appVersion || dev.appVersion });
          }
        } catch {
          rt.status = "offline";
          rt.lastError = "设备离线";
          rt.lastChecked = Date.now();
        }
        return;
      }
      try {
        const cap = await apiForDevice(dev, "/capture", { timeoutMs: 2600, silentAuth: true });
        rt.status = "online";
        rt.capture = cap;
        rt.lastError = "";
        rt.lastChecked = Date.now();
        if (dev.deviceId === state.deviceId) {
          state.capture = cap;
          state.online = true;
        }
      } catch {
        // apiForDevice already recorded offline/unauthorized status on rt
      }
    })
  );
  renderSidebarDevices();
  updateSidebarStatus();
  updateCaptureHeaderUi();
  updateMultiDeviceStrip();
  updateDeviceStatusBanner();
}

/* ==================== MODALS ==================== */
function openModal({ title, body, footer = "", size = "", onMount = null }) {
  closeModal();
  const backdrop = document.createElement("div");
  backdrop.className = "modal-backdrop";
  backdrop.innerHTML = `
    <section class="modal ${size}" role="dialog" aria-modal="true">
      <header class="modal-head">
        <h2>${title}</h2>
        <button class="btn btn-ghost btn-icon-sm" type="button" data-close title="关闭 (Esc)">${icon("x")}</button>
      </header>
      <div class="modal-body">${body}</div>
      ${footer ? `<footer class="modal-foot">${footer}</footer>` : ""}
    </section>
  `;
  document.body.append(backdrop);
  backdrop.addEventListener("click", event => {
    if (event.target === backdrop || event.target.closest("[data-close]")) closeModal();
  });
  if (onMount) onMount(backdrop);
  return backdrop;
}

function closeModal() {
  $(".modal-backdrop")?.remove();
}

function confirmModal({ title, message, confirmText = "确认", danger = false, onConfirm }) {
  openModal({
    title,
    body: `<p style="margin:0;color:var(--text-2);line-height:1.6">${message}</p>`,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn ${danger ? "btn-danger-solid" : "btn-primary"}" type="button" id="modal-confirm-ok">${confirmText}</button>
    `,
    onMount(modal) {
      $("#modal-confirm-ok", modal).onclick = async () => {
        const btn = $("#modal-confirm-ok", modal);
        btn.disabled = true;
        try {
          await onConfirm();
          closeModal();
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

/* ==================== PAIRING VIEW ==================== */
function renderPairing(notice = "") {
  state.shellMounted = false;
  state.mountedPage = "";
  document.title = "连接设备 · SkyNet Desktop";
  const saved = loadDevices();
  const probeAddr = state.baseUrl || location.origin;
  const isOtherOrigin = probeAddr !== location.origin;
  $("#app").innerHTML = `
    <div class="pair-shell">
      <section class="pair-card">
        <div class="brand-row" style="padding:0">
          <div class="brand">
            <span class="brand-mark">${icon("radar")}</span>
            SkyNet
            <span class="brand-tag">Desktop</span>
          </div>
          <button class="btn btn-ghost btn-icon" id="pair-theme" title="切换主题">${icon(state.theme === "dark" ? "sun" : "moon")}</button>
        </div>
        <h1 style="font-size:20px;margin:20px 0 6px;letter-spacing:-0.02em">配对手机抓包服务</h1>
        <p class="muted" style="margin:0;font-size:12.5px">在手机端 <strong>SkyNet → 工具 → 桌面 Web 控制台</strong> 查看 6 位配对码。</p>

        <div class="pair-target">
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
            <span class="muted" style="font-size:11px;font-weight:600">目标设备地址</span>
            <span class="pill pill-accent" id="probe-status">正在探测…</span>
          </div>
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
            <strong class="mono" style="font-size:13px">${escapeHtml(probeAddr)}</strong>
            ${isOtherOrigin ? `<button class="btn btn-xs btn-ghost" type="button" id="pair-reset-origin">切回当前页</button>` : ""}
          </div>
          <small class="muted" id="probe-device-name" style="font-size:11.5px"></small>
        </div>

        ${notice ? `<div class="notice-banner notice-warn" style="margin-bottom:14px">${icon("alert")}<span>${escapeHtml(notice)}</span></div>` : ""}
        <div id="pair-error" class="notice-banner notice-bad" style="display:none;margin-bottom:14px"></div>

        <form id="pair-form" style="display:flex;flex-direction:column;gap:12px">
          <div class="field-group">
            <label class="field-label" for="pair-code">6 位配对码</label>
            <input id="pair-code" class="pair-code-input" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="000000" autofocus />
          </div>
          <button id="pair-button" class="btn btn-primary" type="submit" style="width:100%;padding:10px 14px;font-size:13.5px">
            ${icon("shield")} 配对并进入控制台
          </button>
        </form>

        ${saved.length ? `
          <div class="pair-saved">
            <div class="sidebar-section-title" style="padding:0;margin-bottom:8px">
              <span>已保存设备 (${saved.length})</span>
              <span class="muted" style="font-weight:400;text-transform:none">点击直接连接</span>
            </div>
            <div class="device-list" id="pair-saved-list" style="max-height:190px">
              ${saved.map(d => `
                <div class="device-item-wrap" style="--dev-color:${escapeHtml(d.color || DEVICE_COLORS[0])}">
                  <button class="device-item" data-saved-switch="${escapeHtml(d.deviceId)}">
                    <div class="device-item-top">
                      <span class="status-dot" data-pair-dot="${escapeHtml(d.deviceId)}"></span>
                      <strong>${escapeHtml(deviceDisplayName(d))}</strong>
                    </div>
                    <div class="device-item-sub">
                      <span class="mono">${escapeHtml(d.address.replace(/^https?:\/\//, ""))}</span>
                      <span data-pair-state="${escapeHtml(d.deviceId)}"></span>
                    </div>
                  </button>
                </div>
              `).join("")}
            </div>
          </div>
        ` : ""}
      </section>
    </div>
  `;

  $("#pair-theme").onclick = () => {
    toggleTheme();
    $("#pair-theme").innerHTML = icon(state.theme === "dark" ? "sun" : "moon");
  };
  $("#pair-reset-origin")?.addEventListener("click", () => {
    state.baseUrl = location.origin;
    renderPairing();
  });

  const codeInput = $("#pair-code");
  codeInput.oninput = () => {
    codeInput.value = codeInput.value.replace(/\D/g, "").slice(0, 6);
  };

  $("#pair-form").onsubmit = async event => {
    event.preventDefault();
    const code = codeInput.value.trim();
    if (code.length < 6) {
      showPairError("请输入完整的 6 位数字配对码");
      return;
    }
    const btn = $("#pair-button");
    btn.disabled = true;
    showPairError("");
    try {
      const result = await pairAt(state.baseUrl, code);
      applyConnectedDevice(result);
      mountShell();
      await loadPage(true);
      loadRules(false);
      pollAllDevicesStatus();
      startPolling();
      toast(`已连接到 ${state.deviceName}`, "success");
    } catch (error) {
      showPairError(error.message);
      btn.disabled = false;
      codeInput.select();
    }
  };

  $$("[data-saved-switch]").forEach(btn => {
    btn.onclick = () => {
      const target = findDevice(btn.dataset.savedSwitch);
      if (!target) return;
      state.deviceId = target.deviceId;
      state.deviceName = deviceDisplayName(target);
      state.address = target.address;
      state.baseUrl = target.address;
      state.token = target.token || "";
      persistSession();
      boot(true);
    };
  });

  probeDevice();
  probeSavedDevicesOnPairing(saved);
}

async function probeSavedDevicesOnPairing(saved) {
  await Promise.allSettled(
    saved.map(async d => {
      const dot = $(`[data-pair-dot="${CSS.escape(d.deviceId)}"]`);
      const label = $(`[data-pair-state="${CSS.escape(d.deviceId)}"]`);
      try {
        const info = await probeDeviceInfo(d.address, d.token || "", 2200);
        if (dot) dot.className = `status-dot ${info.paired ? "online" : "warn"}`;
        if (label) label.textContent = info.paired ? "· 可直连" : "· 需配对";
      } catch {
        if (dot) dot.className = "status-dot offline";
        if (label) label.textContent = "· 离线";
      }
    })
  );
}

function showPairError(msg) {
  const el = $("#pair-error");
  if (!el) return;
  if (!msg) {
    el.style.display = "none";
    return;
  }
  el.style.display = "flex";
  el.innerHTML = `${icon("alert")}<span>${escapeHtml(msg)}</span>`;
}

async function probeDevice() {
  try {
    const info = await probeDeviceInfo(state.baseUrl, "", 3000);
    const badge = $("#probe-status");
    const nameEl = $("#probe-device-name");
    if (badge) {
      badge.className = "pill pill-good";
      badge.textContent = "在线就绪";
    }
    if (nameEl) {
      nameEl.textContent = `${info.deviceName || "Android 设备"}${info.appVersion ? ` · v${info.appVersion}` : ""}`;
    }
  } catch {
    const badge = $("#probe-status");
    if (badge) {
      badge.className = "pill pill-bad";
      badge.textContent = "无法访问";
    }
  }
}

function applyConnectedDevice(result) {
  const saved = saveDevice({
    deviceId: result.deviceId,
    deviceName: result.deviceName || "SkyNet 设备",
    address: result.baseUrl || state.baseUrl,
    token: result.token,
    appVersion: result.appVersion || state.appVersion,
    lastSeen: Date.now(),
  });
  state.token = saved.token;
  state.deviceId = saved.deviceId;
  state.deviceName = deviceDisplayName(saved);
  state.address = saved.address;
  state.baseUrl = saved.address;
  state.appVersion = saved.appVersion || "";
  state.online = true;
  const rt = getRuntime(saved.deviceId);
  rt.status = "online";
  rt.lastError = "";
  persistSession();
}

function persistSession() {
  sessionStorage.setItem("skynet_token", state.token || "");
  sessionStorage.setItem("skynet_device_id", state.deviceId || "");
  sessionStorage.setItem("skynet_device_name", state.deviceName || "");
  sessionStorage.setItem("skynet_base_url", state.baseUrl || location.origin);
  sessionStorage.setItem("skynet_view_mode", state.viewMode || "single");
}

/* ==================== APP SHELL ==================== */
function mountShell() {
  if (!state.token && !loadDevices().some(d => d.token)) return renderPairing();
  state.shellMounted = true;
  state.mountedPage = "";

  $("#app").innerHTML = `
    <div class="shell">
      <aside class="sidebar">
        <div class="brand-row">
          <div class="brand">
            <span class="brand-mark">${icon("radar")}</span>
            SkyNet
            <span class="brand-tag">Desktop</span>
          </div>
          <button class="btn btn-ghost btn-icon-sm" id="btn-theme" title="切换深浅色主题"></button>
        </div>

        <div class="device-card" id="sidebar-device-card">
          <div class="device-card-head">
            <span class="status-dot online" id="sidebar-dot"></span>
            <span class="device-card-name" id="sidebar-device-name"></span>
            <button class="btn btn-ghost btn-icon-sm" id="btn-manage-active-device" title="重命名 / 更新地址 / 重新配对">${icon("edit", "ico-sm")}</button>
          </div>
          <div class="device-card-addr">
            <span id="sidebar-device-addr"></span>
            <button class="btn btn-ghost btn-icon-sm" id="btn-copy-addr" title="复制设备地址">${icon("copy", "ico-sm")}</button>
          </div>
        </div>

        <nav class="nav" aria-label="主导航">
          <button class="nav-btn" data-page="capture">
            ${icon("activity")}
            <span>抓包分析</span>
            <span class="nav-badge" id="nav-badge-flows">0</span>
          </button>
          <button class="nav-btn" data-page="rules">
            ${icon("sliders")}
            <span>规则与断点</span>
            <span class="nav-badge" id="nav-badge-rules">0</span>
          </button>
          <button class="nav-btn" data-page="apps">
            ${icon("grid")}
            <span>应用管理</span>
            <span class="nav-badge" id="nav-badge-apps">白名单</span>
          </button>
        </nav>

        <div class="device-section">
          <div class="sidebar-section-title">
            <span id="sidebar-device-count">局域网设备</span>
            <button class="btn btn-ghost btn-xs" id="btn-add-device">${icon("plus", "ico-sm")} 添加</button>
          </div>
          <div id="all-devices-wrap"></div>
          <div class="device-list" id="sidebar-device-list"></div>
        </div>

        <div class="sidebar-footer">
          <div class="sidebar-footer-row">
            <button class="btn btn-sm" id="btn-disconnect" style="flex:1" title="断开当前网页会话">
              ${icon("logout", "ico-sm")} 断开
            </button>
            <button class="btn btn-sm btn-danger" id="btn-stop-remote" title="停止当前手机的桌面 Web 服务">
              ${icon("power", "ico-sm")}
            </button>
          </div>
          <div class="sidebar-meta">
            <span id="sidebar-sync-text">实时同步中</span>
            <span class="mono" id="sidebar-version"></span>
          </div>
        </div>
      </aside>
      <main class="main" id="main"></main>
    </div>
  `;

  $("#btn-theme").onclick = toggleTheme;
  $("#btn-copy-addr").onclick = () => copyText(state.address, "已复制设备地址");
  $("#btn-manage-active-device").onclick = () => {
    if (state.deviceId) openDeviceManageModal(state.deviceId);
  };
  $("#btn-add-device").onclick = openAddDeviceModal;
  $("#btn-disconnect").onclick = () => {
    state.token = "";
    state.viewMode = "single";
    sessionStorage.removeItem("skynet_token");
    sessionStorage.setItem("skynet_view_mode", "single");
    stopPolling();
    renderPairing("已断开当前会话。");
  };
  $("#btn-stop-remote").onclick = () => {
    const dev = getCurrentDevice();
    confirmModal({
      title: "停止手机端桌面 Web 服务",
      message: `确定要停止 <strong>${escapeHtml(deviceDisplayName(dev))}</strong> 上的桌面 Web 服务吗？停止后该设备的连接令牌将立即失效。`,
      confirmText: "停止服务",
      danger: true,
      async onConfirm() {
        await apiForDevice(dev, "/remote/stop", { method: "POST", body: "{}", silentAuth: true });
        updateDeviceRecord(dev.deviceId, { token: "" });
        const rt = getRuntime(dev.deviceId);
        rt.status = "offline";
        const other = loadDevices().find(d => d.deviceId !== dev.deviceId && d.token);
        if (other) {
          toast(`已停止 ${deviceDisplayName(dev)}，已自动切换到 ${deviceDisplayName(other)}`);
          switchDevice(other.deviceId);
        } else {
          state.token = "";
          sessionStorage.removeItem("skynet_token");
          stopPolling();
          renderPairing("手机端桌面 Web 服务已停止。");
        }
      },
    });
  };

  $$(".nav-btn").forEach(btn => {
    btn.onclick = () => {
      const targetPage = btn.dataset.page;
      if (state.page === targetPage && !(targetPage !== "capture" && state.viewMode === "all")) return;
      saveCurrentScopeFilter();
      state.page = targetPage;
      if (targetPage !== "capture" && state.viewMode === "all") {
        // Ensure active single device is online if possible
        const onlineDev = findDevice(state.deviceId)?.token
          ? findDevice(state.deviceId)
          : loadDevices().find(d => d.token && getRuntime(d.deviceId).status === "online") || loadDevices()[0];
        if (onlineDev && onlineDev.deviceId !== state.deviceId) {
          bindActiveDeviceFields(onlineDev);
        }
        state.viewMode = "single";
        persistSession();
      }
      restoreScopeFilter(getScopeKey());
      updateSidebarStatus();
      renderSidebarDevices();
      mountCurrentPage();
      loadPage(true);
    };
  });

  updateSidebarStatus();
  renderSidebarDevices();
  mountCurrentPage();
}

function bindActiveDeviceFields(device) {
  state.deviceId = device.deviceId;
  state.deviceName = deviceDisplayName(device);
  state.address = device.address;
  state.baseUrl = device.address;
  state.token = device.token || "";
  state.appVersion = device.appVersion || "";
  const rt = getRuntime(device.deviceId);
  state.online = rt.status === "online";
  state.capture = rt.capture || {};
  state.appMap = rt.appMap || new Map();
  persistSession();
}

function updateSidebarStatus() {
  if (!state.shellMounted) return;
  const agg = isAggregatedMode();
  const devices = loadDevices();
  const pageTitles = { capture: agg ? "全部设备 · 抓包分析" : "抓包分析", rules: "规则与断点", apps: "应用管理" };
  document.title = `${pageTitles[state.page] || "控制台"} · SkyNet`;

  const themeBtn = $("#btn-theme");
  if (themeBtn) themeBtn.innerHTML = icon(state.theme === "dark" ? "sun" : "moon");

  const dot = $("#sidebar-dot");
  const nameEl = $("#sidebar-device-name");
  const addrEl = $("#sidebar-device-addr");
  const editBtn = $("#btn-manage-active-device");
  const copyBtn = $("#btn-copy-addr");
  const verEl = $("#sidebar-version");

  if (agg) {
    const onlineCount = devices.filter(d => getRuntime(d.deviceId).status === "online").length;
    const capCount = devices.filter(d => getRuntime(d.deviceId).status === "online" && getRuntime(d.deviceId).capture?.capturing).length;
    if (dot) {
      dot.className = `status-dot ${capCount > 0 ? "recording" : onlineCount > 0 ? "online" : "offline"}`;
      dot.title = `${onlineCount}/${devices.length} 台设备在线，${capCount} 台抓包中`;
    }
    if (nameEl) nameEl.textContent = `全部设备 (${devices.length} 台)`;
    if (addrEl) addrEl.textContent = `${onlineCount} 台在线 · ${capCount} 台抓包中`;
    if (editBtn) editBtn.style.display = "none";
    if (copyBtn) copyBtn.style.display = "none";
  } else {
    const cur = getCurrentDevice();
    const rt = getRuntime(cur.deviceId);
    if (dot) {
      const cls = rt.status === "unauthorized" ? "warn" : rt.status === "offline" || !state.online ? "offline" : state.capture.capturing ? "recording" : "online";
      dot.className = `status-dot ${cls}`;
      dot.title = rt.status === "unauthorized" ? "令牌已失效，需重新配对" : rt.status === "offline" ? "设备离线" : state.capture.capturing ? "正在抓包" : "已连接（未抓包）";
    }
    if (nameEl) nameEl.textContent = deviceDisplayName(cur);
    if (addrEl) addrEl.textContent = (cur.address || state.address).replace(/^https?:\/\//, "");
    if (editBtn) editBtn.style.display = "inline-flex";
    if (copyBtn) copyBtn.style.display = "inline-flex";
  }
  if (verEl) verEl.textContent = state.appVersion ? `v${state.appVersion}` : "";

  const flowBadge = $("#nav-badge-flows");
  if (flowBadge) {
    if (agg) {
      const totalAll = devices.reduce((acc, d) => acc + (getRuntime(d.deviceId).capture?.flowCount || 0), 0);
      const anyCap = devices.some(d => getRuntime(d.deviceId).capture?.capturing);
      flowBadge.textContent = String(totalAll || state.totalFlows);
      flowBadge.className = `nav-badge ${anyCap ? "accent" : ""}`;
    } else {
      flowBadge.textContent = String(state.capture.flowCount ?? state.flows.length);
      flowBadge.className = `nav-badge ${state.capture.capturing ? "accent" : ""}`;
    }
  }
  const ruleBadge = $("#nav-badge-rules");
  if (ruleBadge) {
    const totalPending = agg
      ? devices.reduce((acc, d) => acc + (getRuntime(d.deviceId).capture?.pendingBreakpoints || 0), 0)
      : (state.capture.pendingBreakpoints ?? state.pending.length);
    if (totalPending > 0) {
      ruleBadge.textContent = `${totalPending} 断点`;
      ruleBadge.className = "nav-badge warn";
    } else {
      ruleBadge.textContent = String(state.rules.length + state.breakpoints.length);
      ruleBadge.className = "nav-badge";
    }
  }
  const appsBadge = $("#nav-badge-apps");
  if (appsBadge) {
    const mode = state.capture.mode || "whitelist";
    const count = (state.capture.targetUids || []).length;
    appsBadge.textContent = mode === "all" ? "全局" : `${modeLabel(mode)} ${count}`;
  }

  const syncEl = $("#sidebar-sync-text");
  if (syncEl) {
    const anyOnline = devices.some(d => getRuntime(d.deviceId).status === "online") || state.online;
    syncEl.textContent = !anyOnline ? "连接异常" : state.pollingPaused ? "实时同步已暂停" : agg ? "多设备同步中" : "实时同步中";
  }

  const stopRemoteBtn = $("#btn-stop-remote");
  if (stopRemoteBtn) stopRemoteBtn.style.display = agg ? "none" : "inline-flex";

  $$(".nav-btn").forEach(btn => btn.classList.toggle("active", btn.dataset.page === state.page));
}

function renderSidebarDevices() {
  const root = $("#sidebar-device-list");
  const allWrap = $("#all-devices-wrap");
  const titleEl = $("#sidebar-device-count");
  if (!root) return;
  const devices = loadDevices();
  if (titleEl) titleEl.textContent = `局域网设备 (${devices.length})`;

  if (allWrap) {
    if (devices.length >= 2) {
      const totalFlows = devices.reduce((acc, d) => acc + (getRuntime(d.deviceId).capture?.flowCount || 0), 0);
      const capCount = devices.filter(d => getRuntime(d.deviceId).status === "online" && getRuntime(d.deviceId).capture?.capturing).length;
      const active = isAggregatedMode();
      allWrap.innerHTML = `
        <button class="all-devices-btn ${active ? "active" : ""}" id="btn-all-devices-mode" title="同时实时查看并控制多台设备的抓包流量">
          ${icon("layers", "ico-sm")}
          <span style="flex:1">全部设备 (聚合)</span>
          <span class="nav-badge ${capCount > 0 ? "accent" : ""}">${capCount ? `${capCount}抓包 · ` : ""}${totalFlows}</span>
        </button>`;
      $("#btn-all-devices-mode", allWrap).onclick = switchToAllDevices;
    } else {
      allWrap.innerHTML = "";
    }
  }

  if (!devices.length) {
    root.innerHTML = `<div class="muted" style="padding:6px 8px;font-size:12px">暂无设备</div>`;
    return;
  }

  const agg = isAggregatedMode();
  root.innerHTML = devices
    .map(d => {
      const rt = getRuntime(d.deviceId);
      const cap = rt.capture || {};
      const isOnline = rt.status === "online";
      const isUnauth = rt.status === "unauthorized" || !d.token;
      const isActive = !agg && d.deviceId === state.deviceId;
      const dotCls = isUnauth ? "warn" : !isOnline ? "offline" : cap.capturing ? "recording" : "online";
      const statusText = isUnauth
        ? "需重新配对"
        : !isOnline
          ? "离线"
          : cap.capturing
            ? `抓包中 · ${cap.flowCount ?? 0}条`
            : `待机 · ${cap.flowCount ?? 0}条`;
      const pendingBp = isOnline ? (cap.pendingBreakpoints || 0) : 0;
      const hostShort = d.address.replace(/^https?:\/\//, "").replace(/:18082$/, "");

      return `
        <div class="device-item-wrap ${isActive ? "active" : ""} ${isUnauth || !isOnline ? "needs-attention" : ""}" style="--dev-color:${escapeHtml(d.color || DEVICE_COLORS[0])}">
          <button class="device-item" data-switch-device="${escapeHtml(d.deviceId)}" title="${escapeHtml(deviceDisplayName(d))} · ${escapeHtml(d.address)}">
            <div class="device-item-top">
              <span class="status-dot ${dotCls}"></span>
              <strong>${escapeHtml(deviceDisplayName(d))}</strong>
              ${pendingBp > 0 ? `<span class="device-bp-pill" data-jump-bp="${escapeHtml(d.deviceId)}" title="点击处理该设备的待处理断点">${pendingBp}断点</span>` : ""}
            </div>
            <div class="device-item-sub">
              <span>${escapeHtml(statusText)}</span>
              <span>·</span>
              <span class="mono">${escapeHtml(hostShort)}</span>
            </div>
          </button>
          <div class="device-item-actions">
            ${isOnline ? `
              <button class="device-mini-btn ${cap.capturing ? "recording" : ""}" data-quick-cap="${escapeHtml(d.deviceId)}" title="${cap.capturing ? "停止抓包" : "开始抓包"}">
                ${icon(cap.capturing ? "square" : "play", "ico-sm")}
              </button>
            ` : `
              <button class="device-mini-btn warn" data-manage-device="${escapeHtml(d.deviceId)}" title="重新配对或更新地址">
                ${icon("shield", "ico-sm")}
              </button>
            `}
            <button class="device-mini-btn" data-manage-device="${escapeHtml(d.deviceId)}" title="管理设备（重命名 / 地址 / 重新配对 / 移除）">
              ${icon("settings", "ico-sm")}
            </button>
          </div>
        </div>`;
    })
    .join("");

  $$("[data-jump-bp]", root).forEach(pill => {
    pill.onclick = event => {
      event.stopPropagation();
      const id = pill.dataset.jumpBp;
      state.page = "rules";
      state.ruleTab = "pending";
      switchDevice(id, { forceMount: true });
    };
  });

  $$("[data-switch-device]", root).forEach(btn => {
    btn.onclick = () => switchDevice(btn.dataset.switchDevice);
  });

  $$("[data-quick-cap]", root).forEach(btn => {
    btn.onclick = event => {
      event.stopPropagation();
      toggleDeviceCapture(btn.dataset.quickCap);
    };
  });

  $$("[data-manage-device]", root).forEach(btn => {
    btn.onclick = event => {
      event.stopPropagation();
      openDeviceManageModal(btn.dataset.manageDevice);
    };
  });
}

function guessSubnetPrefix() {
  try {
    const host = new URL(state.address || location.origin).hostname;
    const m = host.match(/^(\d+\.\d+\.\d+\.)\d+$/);
    return m ? `http://${m[1]}` : "";
  } catch {
    return "";
  }
}

function openAddDeviceModal() {
  const prefix = guessSubnetPrefix();
  const hasExisting = loadDevices().length >= 1;
  openModal({
    title: "添加局域网设备",
    body: `
      <p class="muted" style="margin:0">在另一台手机打开 <strong>SkyNet → 工具 → 桌面 Web 控制台</strong>，输入局域网 IP（默认端口 <code>18082</code> 可省略）和 6 位配对码。</p>
      <form id="add-device-form" class="form-grid">
        <label class="field-group wide">
          <span class="field-label">
            <span>设备地址或 IP</span>
            <button class="btn btn-xs btn-ghost" type="button" id="add-dev-probe">${icon("radar", "ico-sm")} 探测设备</button>
          </span>
          <input class="field mono" name="address" id="add-dev-addr" required value="${escapeHtml(prefix)}" placeholder="例如 192.168.1.25 或 http://192.168.1.25:18082" />
          <small class="muted" id="add-dev-probe-msg" style="font-size:11.5px"></small>
        </label>
        <label class="field-group">
          <span class="field-label">6 位配对码</span>
          <input class="field mono" name="code" id="add-dev-code" required inputmode="numeric" maxlength="6" placeholder="123456" />
        </label>
        <label class="field-group">
          <span class="field-label">自定义备注名 <span class="field-hint">可选</span></span>
          <input class="field" name="alias" placeholder="例如：测试机 B / 小号" maxlength="32" />
        </label>
        ${hasExisting ? `
          <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:9px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
            <div>
              <strong style="font-size:12.5px">配对后进入「全部设备」聚合视图</strong>
              <div class="muted" style="font-size:11px;margin-top:2px">同时查看并对比所有手机的抓包流量</div>
            </div>
            <label class="switch">
              <input type="checkbox" name="openAllMode" ${isAggregatedMode() ? "checked" : ""} />
              <span class="switch-track"></span>
            </label>
          </div>
        ` : ""}
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="add-device-form" id="add-device-submit">配对并添加</button>
    `,
    onMount(modal) {
      const addrInput = $("#add-dev-addr", modal);
      const codeInput = $("#add-dev-code", modal);
      const probeMsg = $("#add-dev-probe-msg", modal);

      codeInput.oninput = () => {
        codeInput.value = codeInput.value.replace(/\D/g, "").slice(0, 6);
      };

      const runProbe = async () => {
        const raw = addrInput.value.trim();
        if (!raw || raw.endsWith(".")) return;
        probeMsg.textContent = "正在探测设备…";
        probeMsg.style.color = "var(--muted)";
        try {
          const info = await probeDeviceInfo(raw, "", 2500);
          probeMsg.textContent = `在线：${info.deviceName || "Android 设备"}${info.appVersion ? ` · v${info.appVersion}` : ""} (${info.baseUrl})`;
          probeMsg.style.color = "var(--good)";
        } catch {
          probeMsg.textContent = "暂无法访问该地址，请确认手机与电脑在同一局域网且已开启桌面 Web";
          probeMsg.style.color = "var(--warn)";
        }
      };

      $("#add-dev-probe", modal).onclick = runProbe;
      addrInput.onblur = runProbe;

      $("#add-device-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#add-device-submit", modal);
        btn.disabled = true;
        try {
          const result = await pairAt(String(data.get("address") || ""), data.get("code"));
          const alias = String(data.get("alias") || "").trim();
          const saved = saveDevice({
            deviceId: result.deviceId,
            deviceName: result.deviceName,
            alias,
            address: result.baseUrl,
            token: result.token,
            appVersion: result.appVersion || "",
            lastSeen: Date.now(),
          });
          if (state.includedDeviceIds) state.includedDeviceIds.add(saved.deviceId);
          const rt = getRuntime(saved.deviceId);
          rt.status = "online";
          const openAll = form.elements.namedItem("openAllMode")?.checked;
          closeModal();
          if (openAll && loadDevices().length >= 2) {
            switchToAllDevices();
            toast(`已添加 ${deviceDisplayName(saved)}，已进入多设备聚合视图`, "success");
          } else {
            switchDevice(saved.deviceId, { forceMount: true });
            toast(`已添加并切换到 ${deviceDisplayName(saved)}`, "success");
          }
          pollAllDevicesStatus();
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

function openDeviceManageModal(deviceId) {
  const dev = findDevice(deviceId);
  if (!dev) return;
  const rt = getRuntime(deviceId);
  const needsPair = rt.status === "unauthorized" || !dev.token;
  let pickedColor = dev.color || DEVICE_COLORS[0];

  openModal({
    title: `管理设备 · ${deviceDisplayName(dev)}`,
    body: `
      ${needsPair ? `<div class="notice-banner notice-warn">${icon("alert")}<span>此设备的会话令牌已失效，请在手机端查看新的 6 位配对码并重新配对。</span></div>` : ""}
      ${rt.status === "offline" ? `<div class="notice-banner notice-bad">${icon("alert")}<span>当前无法连接到 ${escapeHtml(dev.address)}。若手机更换了 Wi-Fi IP，可在下方更新地址后测试或重新配对。</span></div>` : ""}

      <form id="manage-device-form" class="form-grid">
        <label class="field-group wide">
          <span class="field-label">显示名称 / 备注 <span class="field-hint">多台同型号手机可设不同名称</span></span>
          <input class="field" name="alias" value="${escapeHtml(deviceDisplayName(dev))}" maxlength="48" required />
        </label>

        <div class="field-group wide">
          <span class="field-label">设备标识色</span>
          <div class="color-swatches" id="dev-color-swatches">
            ${DEVICE_COLORS.map(c => `<button type="button" class="color-swatch ${c === pickedColor ? "active" : ""}" data-color="${c}" style="background:${c}" title="${c}"></button>`).join("")}
          </div>
        </div>

        <label class="field-group wide">
          <span class="field-label">
            <span>局域网地址（DHCP 变更 IP 时可修改）</span>
            <button class="btn btn-xs btn-ghost" type="button" id="mng-probe-btn">${icon("radar", "ico-sm")} 测试连接</button>
          </span>
          <input class="field mono" name="address" id="mng-addr" value="${escapeHtml(dev.address)}" required />
          <small class="muted" id="mng-probe-msg" style="font-size:11.5px"></small>
        </label>

        <label class="field-group wide">
          <span class="field-label">重新配对（可选：输入新的 6 位配对码）</span>
          <input class="field mono" name="code" id="mng-code" inputmode="numeric" maxlength="6" placeholder="${needsPair ? "请输入手机上显示的 6 位配对码" : "留空表示仅保存名称 / 颜色 / 地址"}" />
        </label>
      </form>
    `,
    footer: `
      <button class="btn btn-danger" type="button" id="mng-remove-btn" style="margin-right:auto">${icon("trash", "ico-sm")} 移除设备</button>
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="manage-device-form" id="mng-save-btn">${needsPair ? "保存并重新配对" : "保存更改"}</button>
    `,
    onMount(modal) {
      const codeInput = $("#mng-code", modal);
      const addrInput = $("#mng-addr", modal);
      const probeMsg = $("#mng-probe-msg", modal);

      codeInput.oninput = () => {
        codeInput.value = codeInput.value.replace(/\D/g, "").slice(0, 6);
      };

      $$("#dev-color-swatches .color-swatch", modal).forEach(btn => {
        btn.onclick = () => {
          pickedColor = btn.dataset.color;
          $$("#dev-color-swatches .color-swatch", modal).forEach(b => b.classList.toggle("active", b === btn));
        };
      });

      $("#mng-probe-btn", modal).onclick = async () => {
        probeMsg.textContent = "正在探测…";
        probeMsg.style.color = "var(--muted)";
        try {
          const info = await probeDeviceInfo(addrInput.value, dev.token || "", 2600);
          probeMsg.textContent = `连接成功：${info.deviceName}${info.paired ? "（当前令牌仍有效）" : "（需要输入配对码）"}`;
          probeMsg.style.color = info.paired ? "var(--good)" : "var(--warn)";
        } catch {
          probeMsg.textContent = "无法连接到此地址";
          probeMsg.style.color = "var(--bad)";
        }
      };

      $("#mng-remove-btn", modal).onclick = () => {
        closeModal();
        confirmModal({
          title: "移除保存的设备",
          message: `确定从浏览器设备列表中移除 <strong>${escapeHtml(deviceDisplayName(dev))}</strong> 吗？（不会影响手机本地数据）`,
          confirmText: "移除",
          danger: true,
          async onConfirm() {
            const wasActive = dev.deviceId === state.deviceId;
            removeSavedDevice(dev.deviceId);
            const remaining = loadDevices();
            if (!remaining.length) {
              state.token = "";
              state.deviceId = "";
              sessionStorage.removeItem("skynet_token");
              stopPolling();
              renderPairing("已移除全部设备，请重新配对。");
              return;
            }
            if (remaining.length < 2 && state.viewMode === "all") {
              state.viewMode = "single";
            }
            if (wasActive || state.viewMode === "all") {
              switchDevice(remaining[0].deviceId, { forceMount: true });
            } else {
              renderSidebarDevices();
              updateSidebarStatus();
              updateMultiDeviceStrip();
            }
            toast("已移除设备");
          },
        });
      };

      $("#manage-device-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#mng-save-btn", modal);
        btn.disabled = true;
        try {
          const nextAlias = String(data.get("alias") || "").trim();
          const nextAddr = normalizeDeviceAddress(String(data.get("address") || dev.address));
          const code = String(data.get("code") || "").trim();

          let token = dev.token || "";
          let serverName = dev.deviceName;
          let appVersion = dev.appVersion || "";

          if (code) {
            if (code.length < 6) throw new Error("请输入完整的 6 位数字配对码");
            const paired = await pairAt(nextAddr, code);
            if (paired.deviceId !== dev.deviceId) {
              // The IP now belongs to a different phone; save that phone cleanly
              saveDevice({
                deviceId: paired.deviceId,
                deviceName: paired.deviceName,
                alias: nextAlias,
                color: pickedColor,
                address: paired.baseUrl,
                token: paired.token,
                appVersion: paired.appVersion || "",
                lastSeen: Date.now(),
              });
              closeModal();
              switchDevice(paired.deviceId, { forceMount: true });
              toast(`已配对设备 ${nextAlias || paired.deviceName}`, "success");
              return;
            }
            token = paired.token;
            serverName = paired.deviceName;
            appVersion = paired.appVersion || appVersion;
            rt.status = "online";
            rt.lastError = "";
          }

          const updated = updateDeviceRecord(dev.deviceId, {
            alias: nextAlias,
            deviceName: serverName,
            color: pickedColor,
            address: nextAddr,
            token,
            appVersion,
            lastSeen: Date.now(),
          });

          // Also push rename to phone if online (gracefully ignore 404 on older APK)
          if (updated?.token && nextAlias && nextAlias !== serverName) {
            apiForDevice(updated, "/device", {
              method: "PUT",
              body: json({ deviceName: nextAlias }),
              timeoutMs: 3000,
              silentAuth: true,
            })
              .then(() => updateDeviceRecord(dev.deviceId, { deviceName: nextAlias }))
              .catch(() => {});
          }

          closeModal();
          renderSidebarDevices();
          updateSidebarStatus();
          updateMultiDeviceStrip();
          updateDeviceStatusBanner();
          if (code || dev.deviceId === state.deviceId || isAggregatedMode()) {
            await loadPage(true);
            pollAllDevicesStatus();
          }
          toast(code ? `${deviceDisplayName(updated)} 已重新配对` : "设备信息已更新", "success");
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

function switchToAllDevices() {
  if (loadDevices().length < 2) return toast("至少添加 2 台设备后可使用聚合抓包", "warn");
  saveCurrentScopeFilter();
  state.viewGeneration++;
  state.page = "capture";
  state.viewMode = "all";
  persistSession();

  restoreScopeFilter("__all__");
  state.flows = [];
  state.totalFlows = 0;
  state.flowsSig = "";
  state.topHosts = [];
  state.capturedApps = [];
  state.selectedFlows.clear();
  state.activeFlowRef = null;
  state.activeFlowDetail = null;

  updateSidebarStatus();
  renderSidebarDevices();
  mountCurrentPage();
  loadPage(true);
}

function switchDevice(id, { forceMount = false } = {}) {
  const device = findDevice(id);
  if (!device) return;
  if (!forceMount && state.viewMode === "single" && id === state.deviceId) return;

  saveCurrentScopeFilter();
  state.viewGeneration++;
  state.viewMode = "single";
  bindActiveDeviceFields(device);
  restoreScopeFilter(device.deviceId);

  // Reset transient per-device view state
  state.flows = [];
  state.totalFlows = 0;
  state.flowsSig = "";
  state.topHosts = [];
  state.capturedApps = [];
  state.syntaxWarning = "";
  state.savedPresets = [];
  state.selectedFlows.clear();
  state.activeFlowRef = null;
  state.activeFlowDetail = null;
  state.rules = [];
  state.breakpoints = [];
  state.pending = [];
  state.apps = [];
  state.appsLoadedForDevice = "";

  updateSidebarStatus();
  renderSidebarDevices();
  mountCurrentPage();
  loadPage(true);
  if (state.page !== "rules" && device.token) loadRules(false);
}

async function toggleDeviceCapture(deviceId) {
  const dev = findDevice(deviceId);
  if (!dev || !dev.token) return openDeviceManageModal(deviceId);
  const rt = getRuntime(deviceId);
  const capturing = Boolean(rt.capture?.capturing);
  try {
    const cap = await apiForDevice(dev, capturing ? "/capture/stop" : "/capture/start", { method: "POST", body: "{}" });
    rt.capture = cap;
    rt.status = "online";
    if (deviceId === state.deviceId) state.capture = cap;
    renderSidebarDevices();
    updateSidebarStatus();
    updateCaptureHeaderUi();
    updateMultiDeviceStrip();
    toast(`${deviceDisplayName(dev)} ${capturing ? "已停止抓包" : "已开始抓包"}`, capturing ? "info" : "success");
    if (state.page === "capture") loadFlows(true);
  } catch (err) {
    toast(`${deviceDisplayName(dev)}: ${err.message}`, "error");
  }
}

async function batchToggleAllDevicesCapture(shouldStart) {
  const targets = getIncludedDevices().filter(d => d.token && getRuntime(d.deviceId).status === "online");
  if (!targets.length) return toast("当前没有在线且已配对的设备", "warn");
  const results = await Promise.allSettled(
    targets.map(async dev => {
      const cap = await apiForDevice(dev, shouldStart ? "/capture/start" : "/capture/stop", { method: "POST", body: "{}" });
      const rt = getRuntime(dev.deviceId);
      rt.capture = cap;
      if (dev.deviceId === state.deviceId) state.capture = cap;
      return dev;
    })
  );
  const okCount = results.filter(r => r.status === "fulfilled").length;
  const failReasons = results.filter(r => r.status === "rejected").map(r => r.reason?.message).filter(Boolean);
  renderSidebarDevices();
  updateSidebarStatus();
  updateCaptureHeaderUi();
  updateMultiDeviceStrip();
  if (okCount) toast(`已${shouldStart ? "启动" : "停止"} ${okCount}/${targets.length} 台设备抓包`, "success");
  if (failReasons.length) toast(failReasons[0], "error");
  if (state.page === "capture") loadFlows(true);
}

function mountCurrentPage() {
  state.mountedPage = state.page;
  if (state.page === "capture") mountCapturePage();
  else if (state.page === "rules") mountRulesPage();
  else if (state.page === "apps") mountAppsPage();
}

/* ==================== FILTER HELPERS ==================== */
function hasActiveFilters(f = state.filter) {
  return Boolean(
    f.query.trim() ||
    f.bodyQuery.trim() ||
    f.reqBodyQuery.trim() ||
    f.resBodyQuery.trim() ||
    f.headerQuery.trim() ||
    f.invertMatch ||
    f.hideAssets ||
    f.onlyRewritten ||
    f.onlyMarked ||
    f.methods.length ||
    f.statusGroups.length ||
    f.contentCategories.length ||
    f.protocolFilter !== "ALL" ||
    f.minDurationMs > 0 ||
    f.minResponseBytes > 0 ||
    f.focusHosts.length ||
    f.excludeHosts.length ||
    f.selectedAppUids.length
  );
}

function activeAdvancedFilterCount(f = state.filter) {
  let n = 0;
  if (f.bodyQuery.trim()) n++;
  if (f.reqBodyQuery.trim()) n++;
  if (f.resBodyQuery.trim()) n++;
  if (f.headerQuery.trim()) n++;
  if (f.useRegex) n++;
  if (f.invertMatch) n++;
  if (f.hideAssets) n++;
  if (f.onlyRewritten) n++;
  if (f.onlyMarked) n++;
  if (f.methods.length) n++;
  if (f.statusGroups.length) n++;
  if (f.contentCategories.length) n++;
  if (f.protocolFilter !== "ALL") n++;
  if (f.minDurationMs > 0) n++;
  if (f.minResponseBytes > 0) n++;
  if (f.focusHosts.length) n++;
  if (f.excludeHosts.length) n++;
  if (f.selectedAppUids.length) n++;
  return n;
}

function toggleArrayItem(arr, item) {
  return arr.includes(item) ? arr.filter(x => x !== item) : [...arr, item];
}

function updateFilter(patch, { debounce = false, syncQueryInput = true } = {}) {
  state.filter = { ...state.filter, ...patch };
  updateFilterUi(syncQueryInput);
  clearTimeout(state.searchTimer);
  if (debounce) {
    state.searchTimer = setTimeout(() => loadFlows(true), 240);
  } else {
    loadFlows(true);
  }
}

function resetAllFilters() {
  state.filter = createDefaultFilter();
  state.syntaxWarning = "";
  updateFilterUi(true);
  loadFlows(true);
  toast("已重置全部过滤条件");
}

function appendFilterSnippet(snippet) {
  const cur = state.filter.query.trim();
  const next = cur ? `${cur} ${snippet}` : snippet;
  updateFilter({ query: next }, { debounce: false, syncQueryInput: true });
  const input = $("#flow-query");
  if (input) {
    input.focus();
    input.setSelectionRange(input.value.length, input.value.length);
  }
}

function focusHostFilter(host) {
  const h = (host || "").trim();
  if (!h) return;
  const focusHosts = state.filter.focusHosts.includes(h)
    ? state.filter.focusHosts
    : [...state.filter.focusHosts, h];
  const excludeHosts = state.filter.excludeHosts.filter(x => x !== h);
  updateFilter({ focusHosts, excludeHosts });
  toast(`已聚焦域名：${h}`, "success");
}

function excludeHostFilter(host) {
  const h = (host || "").trim();
  if (!h) return;
  const excludeHosts = state.filter.excludeHosts.includes(h)
    ? state.filter.excludeHosts
    : [...state.filter.excludeHosts, h];
  const focusHosts = state.filter.focusHosts.filter(x => x !== h);
  updateFilter({ focusHosts, excludeHosts });
  toast(`已隐藏域名：${h}`);
}

function focusAppFilter(uid, deviceId = state.deviceId) {
  if (uid === undefined || uid === null || uid < 0) return;
  updateFilter({ selectedAppUids: [uid] });
  const app = resolveAppName(uid, deviceId);
  toast(`仅查看应用：${app.label}`, "success");
}

function filterByPathPrefix(path = "") {
  const clean = String(path).split("?")[0];
  const lastSlash = clean.lastIndexOf("/");
  const prefix = lastSlash > 0 ? clean.slice(0, lastSlash) : clean;
  if (!prefix) return;
  const escaped = escapeRegExp(prefix).replace(/\\/g, "\\\\").replace(/"/g, '\\"');
  appendFilterSnippet(`path:"^${escaped}"`);
  toast(`已添加路径筛选：${prefix}`);
}

function applyPreset(preset) {
  state.filter = {
    ...createDefaultFilter(),
    query: preset.query || "",
    bodyQuery: preset.bodyQuery || "",
    reqBodyQuery: preset.reqBodyQuery || "",
    resBodyQuery: preset.resBodyQuery || "",
    headerQuery: preset.headerQuery || "",
    useRegex: Boolean(preset.useRegex),
    invertMatch: Boolean(preset.invertMatch),
    hideAssets: Boolean(preset.hideAssets),
    onlyRewritten: Boolean(preset.onlyRewritten),
    methods: [...(preset.methods || [])],
    statusGroups: [...(preset.statusGroups || [])],
    contentCategories: [...(preset.contentCategories || [])],
    protocolFilter: preset.protocolFilter || "ALL",
    minDurationMs: Number(preset.minDurationMs || 0),
    minResponseBytes: Number(preset.minResponseBytes || 0),
    focusHosts: [...(preset.focusHosts || [])],
    excludeHosts: [...(preset.excludeHosts || [])],
    selectedAppUids: [...(preset.selectedAppUids || [])],
  };
  updateFilterUi(true);
  loadFlows(true);
  toast(`已应用预设：${preset.name}`, "success");
}

function getPresetTargetDevice() {
  const cur = getCurrentDevice();
  if (cur?.token && getRuntime(cur.deviceId).status !== "offline") return cur;
  return loadDevices().find(d => d.token && getRuntime(d.deviceId).status === "online") || cur;
}

async function loadFilterPresets() {
  const dev = getPresetTargetDevice();
  if (!dev?.token) return;
  try {
    const list = await apiForDevice(dev, "/filter-presets", { silentAuth: true });
    if (Array.isArray(list)) state.savedPresets = list;
  } catch {
    // Non-fatal
  }
}

async function saveCurrentPreset(name) {
  const clean = name.trim();
  if (!clean) throw new Error("请输入预设名称");
  const f = state.filter;
  const preset = {
    id: `preset_${Date.now()}`,
    name: clean,
    query: f.query,
    bodyQuery: f.bodyQuery,
    reqBodyQuery: f.reqBodyQuery,
    resBodyQuery: f.resBodyQuery,
    headerQuery: f.headerQuery,
    hideAssets: f.hideAssets,
    onlyRewritten: f.onlyRewritten,
    onlyMarked: false,
    useRegex: f.useRegex,
    invertMatch: f.invertMatch,
    methods: f.methods,
    statusGroups: f.statusGroups,
    contentCategories: f.contentCategories,
    protocolFilter: f.protocolFilter,
    minDurationMs: f.minDurationMs,
    minResponseBytes: f.minResponseBytes,
    focusHosts: f.focusHosts,
    excludeHosts: f.excludeHosts,
    selectedAppUids: f.selectedAppUids,
    builtIn: false,
  };
  const next = [preset, ...state.savedPresets.filter(p => p.name !== clean)];
  const dev = getPresetTargetDevice();
  const saved = await apiForDevice(dev, "/filter-presets", { method: "PUT", body: json(next) });
  state.savedPresets = Array.isArray(saved) ? saved : next;
  toast(`预设「${clean}」已保存并同步到 ${deviceDisplayName(dev)}`, "success");
}

async function deleteSavedPreset(id) {
  const next = state.savedPresets.filter(p => p.id !== id);
  const dev = getPresetTargetDevice();
  const saved = await apiForDevice(dev, "/filter-presets", { method: "PUT", body: json(next) });
  state.savedPresets = Array.isArray(saved) ? saved : next;
  toast("预设已删除");
}

function openSavePresetModal() {
  if (!hasActiveFilters()) return toast("当前没有生效的过滤条件", "warn");
  openModal({
    title: "保存过滤预设",
    body: `
      <p class="muted" style="margin:0">保存后将同步到手机端 SkyNet，在电脑与手机上均可一键复用当前筛选组合。</p>
      <form id="save-preset-form" class="form-grid">
        <label class="field-group wide">
          <span class="field-label">预设名称</span>
          <input class="field" name="name" required maxlength="40" placeholder="例如：核心下单接口异常排查" autofocus />
        </label>
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="save-preset-form" id="save-preset-ok">保存预设</button>
    `,
    onMount(modal) {
      $("#save-preset-form", modal).onsubmit = async event => {
        event.preventDefault();
        const name = new FormData(event.currentTarget).get("name");
        const btn = $("#save-preset-ok", modal);
        btn.disabled = true;
        try {
          await saveCurrentPreset(String(name || ""));
          closeModal();
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

function closeContextMenu() {
  $(".ctx-menu")?.remove();
}

function openPresetsMenu(anchor) {
  closeContextMenu();
  const rect = anchor.getBoundingClientRect();
  const menu = document.createElement("div");
  menu.className = "ctx-menu";
  menu.style.minWidth = "240px";
  menu.innerHTML = `
    <div class="ctx-head">快捷过滤预设</div>
    ${BUILT_IN_PRESETS.map(p => `<button class="ctx-item" data-preset-builtin="${p.id}">${icon("zap", "ico-sm")} <span>${escapeHtml(p.name)}</span></button>`).join("")}
    ${state.savedPresets.length ? `<div class="ctx-sep"></div><div class="ctx-head">已保存（与手机同步）</div>${state.savedPresets.map(p => `<button class="ctx-item" data-preset-saved="${escapeHtml(p.id)}">${icon("bookmark", "ico-sm")} <span style="flex:1;overflow:hidden;text-overflow:ellipsis">${escapeHtml(p.name)}</span></button>`).join("")}` : ""}
    <div class="ctx-sep"></div>
    <button class="ctx-item" id="ctx-save-preset">${icon("plus", "ico-sm")} 保存当前条件为预设…</button>
    ${hasActiveFilters() ? `<button class="ctx-item danger" id="ctx-reset-presets">${icon("x", "ico-sm")} 重置全部筛选</button>` : ""}
  `;
  document.body.append(menu);
  const mw = menu.offsetWidth || 240;
  const mh = menu.offsetHeight || 260;
  menu.style.left = `${Math.max(8, Math.min(window.innerWidth - mw - 8, rect.left))}px`;
  menu.style.top = `${Math.max(8, Math.min(window.innerHeight - mh - 8, rect.bottom + 6))}px`;

  $$("[data-preset-builtin]", menu).forEach(btn => {
    btn.onclick = () => {
      const p = BUILT_IN_PRESETS.find(x => x.id === btn.dataset.presetBuiltin);
      closeContextMenu();
      if (p) applyPreset(p);
    };
  });
  $$("[data-preset-saved]", menu).forEach(btn => {
    btn.onclick = () => {
      const p = state.savedPresets.find(x => x.id === btn.dataset.presetSaved);
      closeContextMenu();
      if (p) applyPreset(p);
    };
  });
  $("#ctx-save-preset", menu).onclick = () => {
    closeContextMenu();
    openSavePresetModal();
  };
  $("#ctx-reset-presets", menu)?.addEventListener("click", () => {
    closeContextMenu();
    resetAllFilters();
  });
}

function openFlowContextMenu(event, flow) {
  event.preventDefault();
  closeContextMenu();
  const agg = isAggregatedMode();
  const ownerId = flow._deviceId || state.deviceId;
  const ownerDev = findDevice(ownerId);
  const ownerName = flow._deviceName || deviceDisplayName(ownerDev);
  const isFocused = state.filter.focusHosts.includes(flow.host);
  const appInfo = resolveAppName(flow.uid, ownerId);
  const menu = document.createElement("div");
  menu.className = "ctx-menu";
  menu.innerHTML = `
    <div class="ctx-head" title="${escapeHtml(flow.url)}">${agg ? `[${escapeHtml(ownerName)}] ` : ""}${escapeHtml(flow.method)} ${escapeHtml(flow.host)}</div>
    <button class="ctx-item" id="ctx-focus-host">${icon("target", "ico-sm")} ${isFocused ? "取消聚焦此域名" : "聚焦此域名"}</button>
    <button class="ctx-item" id="ctx-exclude-host">${icon("eyeOff", "ico-sm")} 隐藏 / 排除此域名</button>
    ${flow.uid >= 0 ? `<button class="ctx-item" id="ctx-focus-app">${icon("grid", "ico-sm")} 只看应用：${escapeHtml(appInfo.label)}</button>` : ""}
    <button class="ctx-item" id="ctx-path-prefix">${icon("filter", "ico-sm")} 按此路径前缀筛选</button>
    ${agg ? `
      <div class="ctx-sep"></div>
      <button class="ctx-item" id="ctx-only-device">${icon("phone", "ico-sm")} 仅在聚合中显示：${escapeHtml(ownerName)}</button>
      <button class="ctx-item" id="ctx-switch-device">${icon("layers", "ico-sm")} 切换到单设备视图：${escapeHtml(ownerName)}</button>
    ` : ""}
    <div class="ctx-sep"></div>
    <button class="ctx-item" id="ctx-toggle-mark">${icon("bookmark", "ico-sm")} ${flow._marker ? "取消星标" : "星标此请求"}</button>
    <button class="ctx-item" id="ctx-edit-comment">${icon("code", "ico-sm")} 编辑备注</button>
    <button class="ctx-item" id="ctx-copy-url">${icon("copy", "ico-sm")} 复制 URL</button>
    <button class="ctx-item" id="ctx-inspect">${icon("search", "ico-sm")} 查看详情</button>
  `;
  document.body.append(menu);
  const mw = menu.offsetWidth || 230;
  const mh = menu.offsetHeight || 240;
  menu.style.left = `${Math.max(8, Math.min(window.innerWidth - mw - 8, event.clientX))}px`;
  menu.style.top = `${Math.max(8, Math.min(window.innerHeight - mh - 8, event.clientY))}px`;

  $("#ctx-focus-host", menu).onclick = () => {
    closeContextMenu();
    if (isFocused) {
      updateFilter({ focusHosts: state.filter.focusHosts.filter(h => h !== flow.host) });
      toast(`已取消聚焦：${flow.host}`);
    } else {
      focusHostFilter(flow.host);
    }
  };
  $("#ctx-exclude-host", menu).onclick = () => {
    closeContextMenu();
    excludeHostFilter(flow.host);
  };
  $("#ctx-focus-app", menu)?.addEventListener("click", () => {
    closeContextMenu();
    focusAppFilter(flow.uid, ownerId);
  });
  $("#ctx-path-prefix", menu).onclick = () => {
    closeContextMenu();
    filterByPathPrefix(flow.path);
  };
  $("#ctx-only-device", menu)?.addEventListener("click", () => {
    closeContextMenu();
    state.includedDeviceIds = new Set([ownerId]);
    updateMultiDeviceStrip();
    loadFlows(true);
    toast(`当前仅显示来自 ${ownerName} 的流量`);
  });
  $("#ctx-switch-device", menu)?.addEventListener("click", () => {
    closeContextMenu();
    switchDevice(ownerId, { forceMount: true });
  });
  $("#ctx-toggle-mark", menu).onclick = () => {
    closeContextMenu();
    saveFlowAnnotation(flow, !flow._marker, flow._comment || "");
  };
  $("#ctx-edit-comment", menu).onclick = () => {
    closeContextMenu();
    openAnnotationModal(flow);
  };
  $("#ctx-copy-url", menu).onclick = () => {
    closeContextMenu();
    copyText(flow.url || "", "已复制 URL");
  };
  $("#ctx-inspect", menu).onclick = () => {
    closeContextMenu();
    selectFlow(flow.id, ownerId);
  };
}

function openSyntaxHelpModal() {
  openModal({
    title: "过滤表达式语法速查（与手机端完全一致）",
    size: "modal-lg",
    body: `
      <p class="muted" style="margin:0">支持 mitmproxy 与 Charles 风格过滤表达式，可自由组合逻辑运算符（<code>&amp;</code> <code>|</code> <code>!</code> <code>()</code>）。点击右侧示例可直接插入搜索框。</p>
      <div class="syntax-grid">
        ${SYNTAX_HELP_ITEMS.map(
          ([syntax, desc, example]) => `
          <div class="syntax-row">
            <code>${escapeHtml(syntax)}</code>
            <span class="muted">${escapeHtml(desc)}</span>
            <button class="btn btn-xs" type="button" data-insert-syntax="${escapeHtml(example)}">插入 <code>${escapeHtml(example.trim())}</code></button>
          </div>`
        ).join("")}
      </div>
    `,
    footer: `<button class="btn btn-primary" type="button" data-close>知道了</button>`,
    onMount(modal) {
      $$("[data-insert-syntax]", modal).forEach(btn => {
        btn.onclick = () => {
          closeModal();
          appendFilterSnippet(btn.dataset.insertSyntax);
        };
      });
    },
  });
}

function openAdvancedFilterModal() {
  const renderModalContent = modal => {
    const f = state.filter;
    const body = $(".modal-body", modal);
    const minKb = f.minResponseBytes > 0 ? Math.round(f.minResponseBytes / 1024) : "";

    // Merge capturedApps + appMap
    const appChoices = [...state.capturedApps];
    const seenUids = new Set(appChoices.map(a => a.uid));
    for (const uid of f.selectedAppUids) {
      if (!seenUids.has(uid)) {
        const info = resolveAppName(uid);
        appChoices.push({ uid, appName: info.label, count: 0 });
      }
    }

    body.innerHTML = `
      <section class="adv-section">
        <div class="adv-section-head">
          <span>快捷过滤预设（内置 + 手机同步）</span>
          <button class="btn btn-xs" type="button" id="adv-save-preset" ${hasActiveFilters(f) ? "" : "disabled"}>${icon("bookmark", "ico-sm")} 保存当前</button>
        </div>
        <div class="chip-wrap">
          ${BUILT_IN_PRESETS.map(p => `<button class="qchip" type="button" data-adv-builtin="${p.id}">${escapeHtml(p.name)}</button>`).join("")}
          ${state.savedPresets.map(p => `
            <span class="removable-tag focus" style="padding-right:4px">
              <span style="cursor:pointer" data-adv-saved="${escapeHtml(p.id)}">${escapeHtml(p.name)}</span>
              <button type="button" data-adv-del-preset="${escapeHtml(p.id)}" title="删除预设">${icon("x", "ico-sm")}</button>
            </span>`).join("")}
        </div>
      </section>

      <section class="adv-section">
        <div class="adv-section-head">
          <span>正文与标头深度搜索</span>
          <div style="display:flex;gap:12px;font-weight:500">
            <label class="switch" style="font-size:12px"><input type="checkbox" id="adv-regex" ${f.useRegex ? "checked" : ""} /><span class="switch-track"></span><span>正则模式</span></label>
            <label class="switch" style="font-size:12px"><input type="checkbox" id="adv-invert" ${f.invertMatch ? "checked" : ""} /><span class="switch-track"></span><span>反选结果</span></label>
          </div>
        </div>
        <div class="form-grid">
          <label class="field-group">
            <span class="field-label">全部正文（请求 + 响应 + WS）</span>
            <input class="field mono" id="adv-body-q" value="${escapeHtml(f.bodyQuery)}" placeholder="搜索正文关键词或正则" />
          </label>
          <label class="field-group">
            <span class="field-label">全部 Header（请求 + 响应）</span>
            <input class="field mono" id="adv-header-q" value="${escapeHtml(f.headerQuery)}" placeholder="例如 authorization 或 x-trace" />
          </label>
          <label class="field-group">
            <span class="field-label">仅搜索请求体</span>
            <input class="field mono" id="adv-req-body-q" value="${escapeHtml(f.reqBodyQuery)}" placeholder="请求体关键词" />
          </label>
          <label class="field-group">
            <span class="field-label">仅搜索响应体</span>
            <input class="field mono" id="adv-res-body-q" value="${escapeHtml(f.resBodyQuery)}" placeholder="响应体关键词" />
          </label>
        </div>
      </section>

      <section class="adv-section">
        <div class="adv-section-head"><span>域名聚焦 / 排除（支持通配符 *）</span></div>
        <div style="display:flex;gap:6px">
          <input class="field mono" id="adv-host-input" placeholder="输入域名或通配符，例如 *.api.example.com" style="flex:1" />
          <button class="btn btn-sm" type="button" id="adv-add-focus">${icon("target", "ico-sm")} 聚焦</button>
          <button class="btn btn-sm btn-danger" type="button" id="adv-add-exclude">${icon("eyeOff", "ico-sm")} 排除</button>
        </div>
        ${(f.focusHosts.length || f.excludeHosts.length) ? `
          <div class="chip-wrap">
            ${f.focusHosts.map(h => `<span class="removable-tag focus">聚焦: ${escapeHtml(h)}<button type="button" data-rm-focus="${escapeHtml(h)}">${icon("x", "ico-sm")}</button></span>`).join("")}
            ${f.excludeHosts.map(h => `<span class="removable-tag exclude">排除: ${escapeHtml(h)}<button type="button" data-rm-exclude="${escapeHtml(h)}">${icon("x", "ico-sm")}</button></span>`).join("")}
          </div>
        ` : ""}
        ${state.topHosts.length ? `
          <div class="muted" style="font-size:11px">当前捕获热门域名（点击快捷聚焦或排除）</div>
          <div class="facet-list">
            ${state.topHosts.map(({ host, count }) => {
              const focused = f.focusHosts.includes(host);
              const excluded = f.excludeHosts.includes(host);
              return `
                <div class="facet-row">
                  <span class="facet-host" title="${escapeHtml(host)}">${escapeHtml(host)}</span>
                  <span class="pill tabular">${count}</span>
                  <button class="btn btn-xs ${focused ? "btn-primary" : "btn-ghost"}" type="button" data-facet-focus="${escapeHtml(host)}" title="聚焦此域名">${icon("target", "ico-sm")}</button>
                  <button class="btn btn-xs ${excluded ? "btn-danger-solid" : "btn-ghost"}" type="button" data-facet-exclude="${escapeHtml(host)}" title="排除此域名">${icon("eyeOff", "ico-sm")}</button>
                </div>`;
            }).join("")}
          </div>
        ` : ""}
      </section>

      ${appChoices.length ? `
        <section class="adv-section">
          <div class="adv-section-head"><span>按应用筛选（当前捕获列表，支持多选）</span></div>
          <div class="chip-wrap">
            ${appChoices.map(a => {
              const active = f.selectedAppUids.includes(a.uid);
              return `<button class="qchip ${active ? "active c-indigo" : ""}" type="button" data-adv-uid="${a.uid}">${escapeHtml(a.appName)} <span class="tabular" style="opacity:.75">(${a.count})</span></button>`;
            }).join("")}
          </div>
        </section>
      ` : ""}

      <section class="adv-section">
        <div class="adv-section-head"><span>内容类型 & 协议</span></div>
        <div class="chip-wrap">
          ${CONTENT_CATEGORIES.map(([key, label]) => `<button class="qchip ${f.contentCategories.includes(key) ? "active" : ""}" type="button" data-adv-cat="${key}">${label}</button>`).join("")}
        </div>
        <div class="chip-wrap" style="margin-top:4px">
          ${PROTOCOL_FILTERS.map(([key, label]) => `<button class="qchip ${f.protocolFilter === key ? "active c-indigo" : ""}" type="button" data-adv-proto="${key}">${label}</button>`).join("")}
        </div>
      </section>

      <section class="adv-section">
        <div class="adv-section-head"><span>耗时与响应体阈值</span></div>
        <div class="form-grid">
          <div class="field-group">
            <span class="field-label">最小耗时 (ms)</span>
            <div style="display:flex;gap:5px;flex-wrap:wrap;align-items:center">
              ${[0, 200, 500, 1000, 3000].map(v => `<button class="qchip ${f.minDurationMs === v ? "active c-warn" : ""}" type="button" data-adv-dur="${v}">${v === 0 ? "不限" : v >= 1000 ? `≥${v / 1000}s` : `≥${v}ms`}</button>`).join("")}
              <input class="field mono" id="adv-dur-custom" type="number" min="0" value="${f.minDurationMs || ""}" placeholder="自定义 ms" style="width:105px;padding:4px 8px" />
            </div>
          </div>
          <div class="field-group">
            <span class="field-label">最小响应大小 (KB)</span>
            <div style="display:flex;gap:5px;flex-wrap:wrap;align-items:center">
              ${[0, 10, 100, 1024].map(kb => `<button class="qchip ${f.minResponseBytes === kb * 1024 ? "active" : ""}" type="button" data-adv-size="${kb}">${kb === 0 ? "不限" : kb >= 1024 ? "≥1MB" : `≥${kb}KB`}</button>`).join("")}
              <input class="field mono" id="adv-size-custom" type="number" min="0" value="${minKb}" placeholder="自定义 KB" style="width:105px;padding:4px 8px" />
            </div>
          </div>
        </div>
      </section>
    `;

    // Bind interactive controls inside modal
    $("#adv-save-preset", body)?.addEventListener("click", () => openSavePresetModal());
    $$("[data-adv-builtin]", body).forEach(btn => {
      btn.onclick = () => {
        const p = BUILT_IN_PRESETS.find(x => x.id === btn.dataset.advBuiltin);
        if (p) { applyPreset(p); renderModalContent(modal); }
      };
    });
    $$("[data-adv-saved]", body).forEach(el => {
      el.onclick = () => {
        const p = state.savedPresets.find(x => x.id === el.dataset.advSaved);
        if (p) { applyPreset(p); renderModalContent(modal); }
      };
    });
    $$("[data-adv-del-preset]", body).forEach(btn => {
      btn.onclick = async () => {
        await deleteSavedPreset(btn.dataset.advDelPreset);
        renderModalContent(modal);
      };
    });

    $("#adv-regex", body).onchange = e => { updateFilter({ useRegex: e.target.checked }); };
    $("#adv-invert", body).onchange = e => { updateFilter({ invertMatch: e.target.checked }); };
    $("#adv-body-q", body).oninput = e => updateFilter({ bodyQuery: e.target.value }, { debounce: true });
    $("#adv-header-q", body).oninput = e => updateFilter({ headerQuery: e.target.value }, { debounce: true });
    $("#adv-req-body-q", body).oninput = e => updateFilter({ reqBodyQuery: e.target.value }, { debounce: true });
    $("#adv-res-body-q", body).oninput = e => updateFilter({ resBodyQuery: e.target.value }, { debounce: true });

    const hostInput = $("#adv-host-input", body);
    $("#adv-add-focus", body).onclick = () => {
      const h = hostInput.value.trim();
      if (!h) return;
      focusHostFilter(h);
      renderModalContent(modal);
    };
    $("#adv-add-exclude", body).onclick = () => {
      const h = hostInput.value.trim();
      if (!h) return;
      excludeHostFilter(h);
      renderModalContent(modal);
    };
    $$("[data-rm-focus]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ focusHosts: state.filter.focusHosts.filter(h => h !== btn.dataset.rmFocus) });
        renderModalContent(modal);
      };
    });
    $$("[data-rm-exclude]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ excludeHosts: state.filter.excludeHosts.filter(h => h !== btn.dataset.rmExclude) });
        renderModalContent(modal);
      };
    });
    $$("[data-facet-focus]", body).forEach(btn => {
      btn.onclick = () => {
        const h = btn.dataset.facetFocus;
        const next = state.filter.focusHosts.includes(h)
          ? { focusHosts: state.filter.focusHosts.filter(x => x !== h) }
          : { focusHosts: [...state.filter.focusHosts, h], excludeHosts: state.filter.excludeHosts.filter(x => x !== h) };
        updateFilter(next);
        renderModalContent(modal);
      };
    });
    $$("[data-facet-exclude]", body).forEach(btn => {
      btn.onclick = () => {
        const h = btn.dataset.facetExclude;
        const next = state.filter.excludeHosts.includes(h)
          ? { excludeHosts: state.filter.excludeHosts.filter(x => x !== h) }
          : { excludeHosts: [...state.filter.excludeHosts, h], focusHosts: state.filter.focusHosts.filter(x => x !== h) };
        updateFilter(next);
        renderModalContent(modal);
      };
    });
    $$("[data-adv-uid]", body).forEach(btn => {
      btn.onclick = () => {
        const uid = Number(btn.dataset.advUid);
        updateFilter({ selectedAppUids: toggleArrayItem(state.filter.selectedAppUids, uid) });
        renderModalContent(modal);
      };
    });
    $$("[data-adv-cat]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ contentCategories: toggleArrayItem(state.filter.contentCategories, btn.dataset.advCat) });
        renderModalContent(modal);
      };
    });
    $$("[data-adv-proto]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ protocolFilter: btn.dataset.advProto });
        renderModalContent(modal);
      };
    });
    $$("[data-adv-dur]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ minDurationMs: Number(btn.dataset.advDur) });
        renderModalContent(modal);
      };
    });
    $("#adv-dur-custom", body).oninput = e => {
      const val = Math.max(0, Number(e.target.value) || 0);
      updateFilter({ minDurationMs: val }, { debounce: true });
    };
    $$("[data-adv-size]", body).forEach(btn => {
      btn.onclick = () => {
        updateFilter({ minResponseBytes: Number(btn.dataset.advSize) * 1024 });
        renderModalContent(modal);
      };
    });
    $("#adv-size-custom", body).oninput = e => {
      const kb = Math.max(0, Number(e.target.value) || 0);
      updateFilter({ minResponseBytes: kb * 1024 }, { debounce: true });
    };
  };

  openModal({
    title: "高级过滤与筛选",
    size: "modal-lg",
    body: "",
    footer: `
      <button class="btn btn-danger" type="button" id="adv-reset-all" style="margin-right:auto">重置全部</button>
      <button class="btn btn-primary" type="button" data-close>完成</button>
    `,
    onMount(modal) {
      renderModalContent(modal);
      $("#adv-reset-all", modal).onclick = () => {
        resetAllFilters();
        renderModalContent(modal);
      };
    },
  });
}

/* ==================== CAPTURE WORKBENCH ==================== */
function mountCapturePage() {
  const main = $("#main");
  const agg = isAggregatedMode();
  main.innerHTML = `
    <header class="topbar">
      <div class="topbar-left" id="capture-topbar-left">
        ${agg ? `
          <button class="btn btn-primary" id="btn-all-start">${icon("play", "ico-sm")} <span>全部开始</span></button>
          <button class="btn btn-danger" id="btn-all-stop">${icon("square", "ico-sm")} <span>全部停止</span></button>
          <span class="config-pill-btn" style="cursor:default" id="capture-config-summary">正在汇总多设备状态…</span>
        ` : `
          <button class="btn btn-primary" id="btn-capture-toggle">
            ${icon("play", "ico-sm")} <span>开始抓包</span>
          </button>
          <button class="config-pill-btn" id="btn-open-config" title="点击修改抓包、上游代理与 Hosts 配置">
            ${icon("settings", "ico-sm")}
            <span id="capture-config-summary">加载配置中…</span>
          </button>
          <button class="btn btn-sm" id="btn-open-diagnostics" title="查看证书、LSPosed 与自动放行域名诊断">
            ${icon("shield", "ico-sm")} 诊断
          </button>
        `}
      </div>
      <div class="actions">
        <button class="btn btn-sm" id="btn-pause-poll" title="暂停/恢复自动轮询">
          ${icon(state.pollingPaused ? "play" : "pause", "ico-sm")}
          <span>${state.pollingPaused ? "已暂停" : "实时"}</span>
        </button>
        <button class="btn btn-sm" id="btn-refresh-flows" title="立即刷新">${icon("refresh", "ico-sm")} 刷新</button>
        ${agg ? "" : `<button class="btn btn-sm" id="btn-sessions" title="保存或加载历史抓包会话">${icon("bookmark", "ico-sm")} 会话</button>`}
        ${agg ? "" : `<button class="btn btn-sm" id="btn-import-har" title="导入本地 .har 文件分析">${icon("plus", "ico-sm")} 导入 HAR</button>`}
        <button class="btn btn-sm" id="btn-export-har">${icon("download", "ico-sm")} 导出 HAR</button>
        <button class="btn btn-sm btn-danger" id="btn-clear-flows">${icon("trash", "ico-sm")} 清空</button>
      </div>
    </header>

    <div class="device-status-banner" id="device-status-banner"></div>
    <div class="multi-device-strip ${agg ? "visible" : ""}" id="multi-device-strip"></div>

    <div class="capture-filter-dock">
      <div class="capture-filterbar">
        <div class="expr-search-box" id="expr-search-box">
          <div class="search-input-wrap">
            ${icon("search", "ico-sm")}
            <input class="search-input" id="flow-query" placeholder="过滤表达式：URL、~m POST、~c 4xx、~b 正文、-排除（按 / 聚焦）" value="${escapeHtml(state.filter.query)}" />
            <button class="search-clear" id="btn-clear-query" type="button" title="清空表达式" style="display:${state.filter.query ? "grid" : "none"}">${icon("x", "ico-sm")}</button>
          </div>
          <button class="expr-toggle" id="btn-toggle-regex" type="button" title="切换正则表达式模式">.*</button>
          <button class="expr-toggle" id="btn-toggle-invert" type="button" title="切换反选模式（显示不匹配的记录）">!</button>
          <button class="expr-toggle" id="btn-syntax-help" type="button" title="过滤表达式语法速查">${icon("help", "ico-sm")}</button>
        </div>

        <button class="btn btn-sm" id="btn-presets" type="button" title="快捷过滤预设">
          ${icon("bookmark", "ico-sm")} 预设
        </button>

        <button class="btn btn-sm" id="btn-advanced-filter" type="button" title="打开高级筛选（正文/Header/域名聚焦/应用/耗时/大小）">
          ${icon("filter", "ico-sm")} 高级筛选 <span class="adv-badge" id="adv-filter-badge" style="display:none">0</span>
        </button>

        <select class="select filter-select" id="sort-flows" title="排序方式">
          <option value="newest">最新优先</option>
          <option value="oldest">最早优先</option>
          <option value="duration">耗时降序</option>
          <option value="size">体积降序</option>
          <option value="status">状态码降序</option>
          <option value="url">URL 升序</option>
          ${agg ? `<option value="device">按设备分组</option>` : ""}
        </select>

        <div class="batch-bar" id="batch-bar">
          <span id="batch-count">已选 0 条</span>
          <button class="btn btn-xs" id="btn-export-selected">${icon("download", "ico-sm")} 导出</button>
          <button class="btn btn-xs btn-danger" id="btn-delete-selected">${icon("trash", "ico-sm")} 删除</button>
          <button class="btn btn-xs btn-ghost" id="btn-unselect-all">取消</button>
        </div>
      </div>

      <div class="syntax-warning-bar" id="syntax-warning-bar"></div>

      <div class="quick-chips-bar" id="quick-chips-bar">
        <button class="qchip" data-q-flag="hideAssets" title="隐藏图片、JS、CSS、字体等静态资源">去静态 !~a</button>
        <button class="qchip" data-q-cat="JSON">JSON</button>
        <button class="qchip" data-q-cat="HTML_XML">HTML</button>
        <button class="qchip" data-q-cat="JS_CSS">JS/CSS</button>
        <button class="qchip" data-q-cat="IMAGE">图片</button>
        <button class="qchip" data-q-cat="WS">WS</button>
        <span class="v-sep"></span>
        ${["GET", "POST", "PUT", "DELETE", "PATCH"].map(m => `<button class="qchip mono" data-q-method="${m}">${m}</button>`).join("")}
        <span class="v-sep"></span>
        <button class="qchip c-good" data-q-status="2xx">2xx</button>
        <button class="qchip" data-q-status="3xx">3xx</button>
        <button class="qchip c-warn" data-q-status="4xx">4xx</button>
        <button class="qchip c-bad" data-q-status="5xx">5xx</button>
        <button class="qchip c-bad" data-q-status="err">ERR</button>
        <span class="v-sep"></span>
        <button class="qchip c-warn" data-q-flag="slow">慢 ≥500ms</button>
        <button class="qchip c-indigo" data-q-flag="onlyRewritten">RW/Mock</button>
        <button class="qchip c-warn" data-q-flag="onlyMarked" title="仅显示已星标的流量（与手机同步）">★ 星标</button>
      </div>

      <div class="active-filters-bar" id="active-filters-bar"></div>
    </div>

    <div class="split-pane">
      <div class="flow-pane">
        <div class="flow-table-wrap" id="flow-table-wrap">
          <table class="flow-table ${agg ? "multi-device" : ""}" id="flow-table">
            <thead>
              <tr>
                <th class="col-check"><input type="checkbox" id="select-all-flows" title="全选当前列表" /></th>
                <th class="col-device">设备</th>
                <th class="col-method">方法</th>
                <th class="col-status">状态</th>
                <th class="col-url">请求地址</th>
                <th class="col-app">应用</th>
                <th class="col-type">类型</th>
                <th class="col-size">大小</th>
                <th class="col-time-ms">耗时</th>
                <th class="col-at">时间</th>
              </tr>
            </thead>
            <tbody id="flow-tbody"></tbody>
          </table>
          <div id="flow-empty"></div>
        </div>
        <div class="flow-statusbar">
          <span id="flow-stats-left">正在加载流量…</span>
          <span id="flow-stats-right" class="muted">提示：单击查看详情 · 右键快捷过滤 · ↑↓ 切换 · / 过滤</span>
        </div>
      </div>

      <div class="split-resizer hidden" id="split-resizer" title="拖动调整详情栏宽度"></div>
      <aside class="inspector-pane hidden" id="inspector-pane" style="width:${state.inspectorWidth}px"></aside>
    </div>
  `;

  if (!agg && state.sortBy === "device") state.sortBy = "newest";
  $("#sort-flows").value = state.sortBy;

  // Topbar actions
  if (agg) {
    $("#btn-all-start").onclick = () => batchToggleAllDevicesCapture(true);
    $("#btn-all-stop").onclick = () => batchToggleAllDevicesCapture(false);
  } else {
    $("#btn-capture-toggle").onclick = captureToggle;
    $("#btn-open-config").onclick = openCaptureConfigModal;
    $("#btn-open-diagnostics")?.addEventListener("click", openDiagnosticsModal);
  }
  $("#btn-pause-poll").onclick = () => {
    state.pollingPaused = !state.pollingPaused;
    updateCaptureHeaderUi();
    updateSidebarStatus();
    toast(state.pollingPaused ? "已暂停实时自动刷新" : "已恢复实时自动刷新");
  };
  $("#btn-refresh-flows").onclick = () => loadCapture(true);
  $("#btn-sessions")?.addEventListener("click", openSessionsModal);
  $("#btn-import-har")?.addEventListener("click", openImportHarModal);
  $("#btn-export-har").onclick = () => openExportHarModal();
  $("#btn-clear-flows").onclick = confirmClearFlows;

  // Filter controls
  const queryInput = $("#flow-query");
  const clearBtn = $("#btn-clear-query");
  queryInput.oninput = () => {
    updateFilter({ query: queryInput.value }, { debounce: true, syncQueryInput: false });
    clearBtn.style.display = queryInput.value ? "grid" : "none";
  };
  queryInput.onkeydown = event => {
    if (event.key === "Enter") {
      clearTimeout(state.searchTimer);
      loadFlows(true);
    }
  };
  clearBtn.onclick = () => {
    updateFilter({ query: "" }, { debounce: false, syncQueryInput: true });
    queryInput.focus();
  };
  $("#btn-toggle-regex").onclick = () => updateFilter({ useRegex: !state.filter.useRegex });
  $("#btn-toggle-invert").onclick = () => updateFilter({ invertMatch: !state.filter.invertMatch });
  $("#btn-syntax-help").onclick = openSyntaxHelpModal;
  $("#btn-presets").onclick = event => {
    event.stopPropagation();
    openPresetsMenu(event.currentTarget);
  };
  $("#btn-advanced-filter").onclick = openAdvancedFilterModal;

  $("#sort-flows").onchange = event => {
    state.sortBy = event.target.value;
    updateFlowRows();
  };

  // Quick chips
  $("#quick-chips-bar").addEventListener("click", event => {
    const btn = event.target.closest(".qchip");
    if (!btn) return;
    if (btn.dataset.qFlag === "hideAssets") {
      updateFilter({ hideAssets: !state.filter.hideAssets });
    } else if (btn.dataset.qFlag === "onlyRewritten") {
      updateFilter({ onlyRewritten: !state.filter.onlyRewritten });
    } else if (btn.dataset.qFlag === "onlyMarked") {
      updateFilter({ onlyMarked: !state.filter.onlyMarked });
    } else if (btn.dataset.qFlag === "slow") {
      updateFilter({ minDurationMs: state.filter.minDurationMs >= 500 ? 0 : 500 });
    } else if (btn.dataset.qCat) {
      updateFilter({ contentCategories: toggleArrayItem(state.filter.contentCategories, btn.dataset.qCat) });
    } else if (btn.dataset.qMethod) {
      updateFilter({ methods: toggleArrayItem(state.filter.methods, btn.dataset.qMethod) });
    } else if (btn.dataset.qStatus) {
      updateFilter({ statusGroups: toggleArrayItem(state.filter.statusGroups, btn.dataset.qStatus) });
    }
  });

  // Active summary removable tags
  $("#active-filters-bar").addEventListener("click", event => {
    const btn = event.target.closest("[data-rm]");
    if (!btn) return;
    const [kind, val] = [btn.dataset.rm, btn.dataset.val || ""];
    if (kind === "reset") return resetAllFilters();
    if (kind === "save") return openSavePresetModal();
    if (kind === "focus") updateFilter({ focusHosts: state.filter.focusHosts.filter(h => h !== val) });
    else if (kind === "exclude") updateFilter({ excludeHosts: state.filter.excludeHosts.filter(h => h !== val) });
    else if (kind === "uid") updateFilter({ selectedAppUids: state.filter.selectedAppUids.filter(u => String(u) !== val) });
    else if (kind === "bodyQuery") updateFilter({ bodyQuery: "" });
    else if (kind === "reqBodyQuery") updateFilter({ reqBodyQuery: "" });
    else if (kind === "resBodyQuery") updateFilter({ resBodyQuery: "" });
    else if (kind === "headerQuery") updateFilter({ headerQuery: "" });
    else if (kind === "protocol") updateFilter({ protocolFilter: "ALL" });
    else if (kind === "minDur") updateFilter({ minDurationMs: 0 });
    else if (kind === "minSize") updateFilter({ minResponseBytes: 0 });
    else if (kind === "invert") updateFilter({ invertMatch: false });
    else if (kind === "regex") updateFilter({ useRegex: false });
  });

  // Selection & batch bar
  $("#select-all-flows").onchange = event => {
    const visible = getSortedFlows();
    if (event.target.checked) {
      visible.forEach(f => state.selectedFlows.add(flowSelectionKey(f)));
    } else {
      state.selectedFlows.clear();
    }
    updateFlowRows();
  };
  $("#btn-export-selected").onclick = () => openExportHarModal("selected");
  $("#btn-delete-selected").onclick = confirmDeleteSelectedFlows;
  $("#btn-unselect-all").onclick = () => {
    state.selectedFlows.clear();
    updateFlowRows();
  };

  // Delegated row click, checkbox, and right-click context menu
  const tbody = $("#flow-tbody");
  tbody.addEventListener("click", event => {
    const check = event.target.closest("[data-flow-check]");
    if (check) {
      const key = check.value;
      if (check.checked) state.selectedFlows.add(key);
      else state.selectedFlows.delete(key);
      updateBatchBarUi();
      return;
    }
    const row = event.target.closest("tr[data-flow-id]");
    if (row) selectFlow(Number(row.dataset.flowId), row.dataset.deviceId || state.deviceId);
  });

  tbody.addEventListener("contextmenu", event => {
    const row = event.target.closest("tr[data-flow-id]");
    if (!row) return;
    const devId = row.dataset.deviceId || state.deviceId;
    const flowId = Number(row.dataset.flowId);
    const flow = state.flows.find(f => f.id === flowId && (f._deviceId || state.deviceId) === devId);
    if (flow) openFlowContextMenu(event, flow);
  });

  initSplitResizer();

  updateCaptureHeaderUi();
  updateDeviceStatusBanner();
  updateMultiDeviceStrip();
  updateFilterUi(true);
  updateFlowRows();
  renderInspector();
}

function flowSelectionKey(flow) {
  return `${flow._deviceId || state.deviceId}::${flow.id}::${flow.timestamp_ms}`;
}

function parseSelectionKey(key) {
  const [deviceId, idStr, tsStr] = String(key).split("::");
  return { deviceId: deviceId || state.deviceId, id: Number(idStr), timestamp_ms: Number(tsStr) };
}

function updateDeviceStatusBanner() {
  const banner = $("#device-status-banner");
  if (!banner) return;
  if (isAggregatedMode()) {
    banner.className = "device-status-banner";
    banner.innerHTML = "";
    return;
  }
  const dev = getCurrentDevice();
  const rt = getRuntime(dev.deviceId);
  if (rt.status === "unauthorized" || !dev.token) {
    banner.className = "device-status-banner visible";
    banner.innerHTML = `
      <div style="display:flex;align-items:center;gap:8px">
        ${icon("alert")}
        <span><strong>${escapeHtml(deviceDisplayName(dev))}</strong> 的配对令牌已失效（可能重启了桌面 Web 服务）。</span>
      </div>
      <div class="actions">
        <button class="btn btn-xs btn-primary" id="banner-repair">${icon("shield", "ico-sm")} 重新配对</button>
      </div>`;
    $("#banner-repair", banner).onclick = () => openDeviceManageModal(dev.deviceId);
  } else if (rt.status === "offline") {
    banner.className = "device-status-banner visible error";
    banner.innerHTML = `
      <div style="display:flex;align-items:center;gap:8px">
        ${icon("alert")}
        <span>无法连接到 <strong>${escapeHtml(deviceDisplayName(dev))}</strong>（${escapeHtml(dev.address)}），请确认局域网连接或更新 IP。</span>
      </div>
      <div class="actions">
        <button class="btn btn-xs" id="banner-retry">${icon("refresh", "ico-sm")} 重试</button>
        <button class="btn btn-xs btn-primary" id="banner-edit-addr">${icon("settings", "ico-sm")} 更新地址 / 重新配对</button>
      </div>`;
    $("#banner-retry", banner).onclick = () => { pollAllDevicesStatus(); loadPage(true); };
    $("#banner-edit-addr", banner).onclick = () => openDeviceManageModal(dev.deviceId);
  } else {
    banner.className = "device-status-banner";
    banner.innerHTML = "";
  }
}

function updateMultiDeviceStrip() {
  const strip = $("#multi-device-strip");
  if (!strip) return;
  if (!isAggregatedMode()) {
    strip.classList.remove("visible");
    strip.innerHTML = "";
    return;
  }
  strip.classList.add("visible");
  const devices = loadDevices();
  const partial = state.includedDeviceIds && state.includedDeviceIds.size < devices.length;

  strip.innerHTML = `
    <span class="muted" style="font-size:11.5px;font-weight:600;margin-right:2px">数据来源：</span>
    ${devices.map(d => {
      const rt = getRuntime(d.deviceId);
      const isOnline = rt.status === "online" && Boolean(d.token);
      const included = isDeviceIncluded(d.deviceId);
      const cap = rt.capture || {};
      const count = isOnline ? (cap.flowCount ?? 0) : 0;
      const issueLabel = !d.token || rt.status === "unauthorized" ? "需配对" : rt.status === "offline" ? "离线" : "";
      return `
        <button class="dev-scope-pill ${issueLabel ? "issue" : included ? "included" : ""}" data-scope-dev="${escapeHtml(d.deviceId)}" data-scope-issue="${issueLabel ? "1" : ""}" title="${issueLabel ? "点击重新配对或更新 IP" : included ? "点击临时隐藏此设备流量" : "点击在聚合视图中包含此设备"}">
          <span class="device-color-dot" style="background:${escapeHtml(d.color || DEVICE_COLORS[0])};opacity:${included && !issueLabel ? 1 : 0.35}"></span>
          <span>${escapeHtml(deviceDisplayName(d))}</span>
          ${issueLabel
            ? `<span class="pill pill-warn" style="padding:0 5px;font-size:10px">${issueLabel}</span>`
            : `<span class="muted tabular" style="font-size:11px">${cap.capturing ? "● " : ""}${count}</span>`}
        </button>`;
    }).join("")}
    ${partial ? `<button class="btn btn-xs btn-ghost" id="btn-include-all-devs" style="margin-left:auto">显示全部设备</button>` : ""}
  `;

  $$("[data-scope-dev]", strip).forEach(btn => {
    btn.onclick = () => {
      const id = btn.dataset.scopeDev;
      if (btn.dataset.scopeIssue === "1") {
        openDeviceManageModal(id);
        return;
      }
      const allIds = loadDevices().map(d => d.deviceId);
      if (!state.includedDeviceIds) {
        state.includedDeviceIds = new Set(allIds);
      }
      if (state.includedDeviceIds.has(id)) {
        if (state.includedDeviceIds.size <= 1) {
          toast("至少保留 1 台设备在聚合视图中", "warn");
          return;
        }
        state.includedDeviceIds.delete(id);
      } else {
        state.includedDeviceIds.add(id);
      }
      if (state.includedDeviceIds.size >= allIds.length) state.includedDeviceIds = null;
      updateMultiDeviceStrip();
      loadFlows(true);
    };
  });

  $("#btn-include-all-devs", strip)?.addEventListener("click", () => {
    state.includedDeviceIds = null;
    updateMultiDeviceStrip();
    loadFlows(true);
  });
}

let splitDrag = null;
let splitListenersBound = false;

function initSplitResizer() {
  const resizer = $("#split-resizer");
  const pane = $("#inspector-pane");
  if (!resizer || !pane) return;

  resizer.addEventListener("mousedown", event => {
    splitDrag = {
      resizer,
      pane,
      startX: event.clientX,
      startW: pane.getBoundingClientRect().width,
    };
    resizer.classList.add("dragging");
    document.body.style.userSelect = "none";
    document.body.style.cursor = "col-resize";
  });

  if (splitListenersBound) return;
  splitListenersBound = true;

  window.addEventListener("mousemove", event => {
    if (!splitDrag) return;
    const dx = splitDrag.startX - event.clientX;
    const next = Math.max(340, Math.min(window.innerWidth * 0.72, splitDrag.startW + dx));
    state.inspectorWidth = Math.round(next);
    splitDrag.pane.style.width = `${state.inspectorWidth}px`;
  });

  window.addEventListener("mouseup", () => {
    if (!splitDrag) return;
    splitDrag.resizer.classList.remove("dragging");
    splitDrag = null;
    document.body.style.userSelect = "";
    document.body.style.cursor = "";
    localStorage.setItem("skynet_inspector_width", String(state.inspectorWidth));
  });
}

function updateFilterUi(syncQueryInput = false) {
  if (state.mountedPage !== "capture") return;
  const f = state.filter;

  if (syncQueryInput) {
    const input = $("#flow-query");
    if (input && input.value !== f.query) input.value = f.query;
    const clearBtn = $("#btn-clear-query");
    if (clearBtn) clearBtn.style.display = f.query ? "grid" : "none";
  }

  const regexBtn = $("#btn-toggle-regex");
  if (regexBtn) regexBtn.classList.toggle("active", f.useRegex);
  const invertBtn = $("#btn-toggle-invert");
  if (invertBtn) invertBtn.className = `expr-toggle ${f.invertMatch ? "active warn" : ""}`;

  const searchBox = $("#expr-search-box");
  if (searchBox) searchBox.classList.toggle("has-error", Boolean(state.syntaxWarning));

  const warnBar = $("#syntax-warning-bar");
  if (warnBar) {
    warnBar.classList.toggle("visible", Boolean(state.syntaxWarning));
    warnBar.innerHTML = state.syntaxWarning ? `${icon("alert", "ico-sm")}<span>${escapeHtml(state.syntaxWarning)}</span>` : "";
  }

  const advCount = activeAdvancedFilterCount(f);
  const advBadge = $("#adv-filter-badge");
  if (advBadge) {
    advBadge.style.display = advCount > 0 ? "inline-flex" : "none";
    advBadge.textContent = String(advCount);
  }

  // Sync quick chips
  $$("#quick-chips-bar .qchip").forEach(btn => {
    let active = false;
    if (btn.dataset.qFlag === "hideAssets") active = f.hideAssets;
    else if (btn.dataset.qFlag === "onlyRewritten") active = f.onlyRewritten;
    else if (btn.dataset.qFlag === "onlyMarked") active = f.onlyMarked;
    else if (btn.dataset.qFlag === "slow") active = f.minDurationMs >= 500;
    else if (btn.dataset.qCat) active = f.contentCategories.includes(btn.dataset.qCat);
    else if (btn.dataset.qMethod) active = f.methods.includes(btn.dataset.qMethod);
    else if (btn.dataset.qStatus) active = f.statusGroups.includes(btn.dataset.qStatus);
    btn.classList.toggle("active", active);
  });

  // Render active summary tags bar
  const bar = $("#active-filters-bar");
  if (!bar) return;
  const active = hasActiveFilters(f);
  bar.classList.toggle("visible", active);
  if (!active) {
    bar.innerHTML = "";
    return;
  }

  const tags = [];
  if (f.useRegex) tags.push(`<span class="removable-tag">正则模式<button data-rm="regex">${icon("x", "ico-sm")}</button></span>`);
  if (f.invertMatch) tags.push(`<span class="removable-tag exclude">反选模式<button data-rm="invert">${icon("x", "ico-sm")}</button></span>`);
  for (const h of f.focusHosts) tags.push(`<span class="removable-tag focus">聚焦: ${escapeHtml(h)}<button data-rm="focus" data-val="${escapeHtml(h)}">${icon("x", "ico-sm")}</button></span>`);
  for (const h of f.excludeHosts) tags.push(`<span class="removable-tag exclude">排除: ${escapeHtml(h)}<button data-rm="exclude" data-val="${escapeHtml(h)}">${icon("x", "ico-sm")}</button></span>`);
  for (const uid of f.selectedAppUids) {
    const info = resolveAppName(uid);
    tags.push(`<span class="removable-tag app">应用: ${escapeHtml(info.label)}<button data-rm="uid" data-val="${uid}">${icon("x", "ico-sm")}</button></span>`);
  }
  if (f.bodyQuery.trim()) tags.push(`<span class="removable-tag">正文: ${escapeHtml(f.bodyQuery)}<button data-rm="bodyQuery">${icon("x", "ico-sm")}</button></span>`);
  if (f.reqBodyQuery.trim()) tags.push(`<span class="removable-tag">请求体: ${escapeHtml(f.reqBodyQuery)}<button data-rm="reqBodyQuery">${icon("x", "ico-sm")}</button></span>`);
  if (f.resBodyQuery.trim()) tags.push(`<span class="removable-tag">响应体: ${escapeHtml(f.resBodyQuery)}<button data-rm="resBodyQuery">${icon("x", "ico-sm")}</button></span>`);
  if (f.headerQuery.trim()) tags.push(`<span class="removable-tag">Header: ${escapeHtml(f.headerQuery)}<button data-rm="headerQuery">${icon("x", "ico-sm")}</button></span>`);
  if (f.protocolFilter !== "ALL") tags.push(`<span class="removable-tag">协议: ${escapeHtml(f.protocolFilter)}<button data-rm="protocol">${icon("x", "ico-sm")}</button></span>`);
  if (f.minDurationMs > 0) tags.push(`<span class="removable-tag">耗时 ≥${f.minDurationMs}ms<button data-rm="minDur">${icon("x", "ico-sm")}</button></span>`);
  if (f.minResponseBytes > 0) tags.push(`<span class="removable-tag">响应 ≥${formatBytes(f.minResponseBytes)}<button data-rm="minSize">${icon("x", "ico-sm")}</button></span>`);

  const totalCount = state.totalFlows || state.capture.flowCount || state.flows.length;
  bar.innerHTML = `
    <span class="muted tabular">筛选命中 <strong style="color:var(--text)">${state.flows.length}</strong> / ${totalCount}</span>
    ${tags.join("")}
    <div style="margin-left:auto;display:flex;gap:6px">
      <button class="btn btn-xs btn-ghost" data-rm="save">${icon("bookmark", "ico-sm")} 保存预设</button>
      <button class="btn btn-xs btn-danger" data-rm="reset">${icon("x", "ico-sm")} 重置全部</button>
    </div>
  `;
}

function updateCaptureHeaderUi() {
  if (state.mountedPage !== "capture") return;
  const agg = isAggregatedMode();
  const pauseBtn = $("#btn-pause-poll");
  if (pauseBtn) {
    pauseBtn.className = `btn btn-sm ${state.pollingPaused ? "btn-warn" : ""}`;
    pauseBtn.innerHTML = `${icon(state.pollingPaused ? "play" : "pause", "ico-sm")} <span>${state.pollingPaused ? "已暂停" : "实时"}</span>`;
  }
  const summary = $("#capture-config-summary");
  if (agg) {
    const devices = loadDevices();
    const onlineDevs = devices.filter(d => d.token && getRuntime(d.deviceId).status === "online");
    const capCount = onlineDevs.filter(d => getRuntime(d.deviceId).capture?.capturing).length;
    if (summary) {
      summary.innerHTML = `<strong>聚合抓包</strong><span class="config-pill-sep">·</span><span>${onlineDevs.length}/${devices.length} 台在线</span><span class="config-pill-sep">·</span><span>${capCount} 台抓包中</span>`;
    }
    const startAllBtn = $("#btn-all-start");
    const stopAllBtn = $("#btn-all-stop");
    if (startAllBtn) startAllBtn.disabled = onlineDevs.length === 0 || capCount === onlineDevs.length;
    if (stopAllBtn) stopAllBtn.disabled = capCount === 0;
    return;
  }

  const btn = $("#btn-capture-toggle");
  if (btn) {
    const running = Boolean(state.capture.capturing);
    btn.className = `btn ${running ? "btn-danger-solid" : "btn-primary"}`;
    btn.innerHTML = `${icon(running ? "square" : "play", "ico-sm")} <span>${running ? "停止抓包" : "开始抓包"}</span>`;
  }
  if (summary) {
    const c = state.capture;
    const modeText = modeLabel(c.mode);
    const appText = c.mode === "all" ? "全部应用" : `${(c.targetUids || []).length} 个应用`;
    const portText = c.portMode === "custom" ? `端口 ${(c.customPorts || []).slice(0, 3).join(",")}` : portModeLabel(c.portMode);
    const quicText = c.blockQuic ? "拦截 QUIC" : "放行 QUIC";
    const netBits = [];
    if (c.upstreamProxyEnabled) netBits.push("上游代理");
    if (c.hostMappingsCount > 0) netBits.push(`Hosts(${c.hostMappingsCount})`);
    if (c.ignoreUpstreamTlsErrors) netBits.push("忽略上游TLS");
    const netText = netBits.length ? `<span class="config-pill-sep">·</span><span style="color:var(--accent)">${escapeHtml(netBits.join(" / "))}</span>` : "";
    summary.innerHTML = `<strong>${escapeHtml(modeText)}</strong><span class="config-pill-sep">·</span><span>${escapeHtml(appText)}</span><span class="config-pill-sep">·</span><span>${escapeHtml(portText)}</span><span class="config-pill-sep">·</span><span>${escapeHtml(quicText)}</span>${netText}`;
  }
}

function getSortedFlows() {
  const list = [...state.flows];
  const agg = isAggregatedMode();
  if (state.sortBy === "oldest") {
    list.sort((a, b) => (agg ? (a.timestamp_ms || 0) - (b.timestamp_ms || 0) : (a.id || 0) - (b.id || 0)) || (a.id || 0) - (b.id || 0));
  } else if (state.sortBy === "duration") {
    list.sort((a, b) => (b.duration_ms || 0) - (a.duration_ms || 0));
  } else if (state.sortBy === "size") {
    list.sort((a, b) => ((b.req_size || 0) + (b.res_size || 0)) - ((a.req_size || 0) + (a.res_size || 0)));
  } else if (state.sortBy === "status") {
    list.sort((a, b) => (b.status || 0) - (a.status || 0));
  } else if (state.sortBy === "url") {
    list.sort((a, b) => (a.url || "").localeCompare(b.url || ""));
  } else if (state.sortBy === "device") {
    list.sort((a, b) => (a._deviceName || "").localeCompare(b._deviceName || "", "zh-CN") || (b.timestamp_ms || 0) - (a.timestamp_ms || 0));
  } else {
    list.sort((a, b) => (agg ? (b.timestamp_ms || 0) - (a.timestamp_ms || 0) : (b.id || 0) - (a.id || 0)) || (b.id || 0) - (a.id || 0));
  }
  return list;
}

function isFlowActive(flow) {
  if (!state.activeFlowRef) return false;
  return state.activeFlowRef.id === flow.id && state.activeFlowRef.deviceId === (flow._deviceId || state.deviceId);
}

function updateFlowRows() {
  if (state.mountedPage !== "capture") return;
  const tbody = $("#flow-tbody");
  const emptyEl = $("#flow-empty");
  if (!tbody || !emptyEl) return;

  const agg = isAggregatedMode();
  $("#flow-table")?.classList.toggle("multi-device", agg);

  const list = getSortedFlows();
  const filtered = hasActiveFilters();
  if (!list.length) {
    tbody.innerHTML = "";
    const anyCapturing = agg
      ? loadDevices().some(d => getRuntime(d.deviceId).capture?.capturing)
      : state.capture.capturing;
    emptyEl.innerHTML = `
      <div class="empty">
        ${icon("activity", "ico-lg")}
        <strong>${state.syntaxWarning ? "请检查过滤表达式语法" : filtered ? "当前过滤条件下无匹配请求" : "暂无抓包记录"}</strong>
        <p>${state.syntaxWarning ? escapeHtml(state.syntaxWarning) : filtered ? `当前共有 ${state.totalFlows} 条抓包记录，尝试调整或重置过滤条件。` : anyCapturing ? "抓包运行中，手机产生网络请求后会自动显示在此处。" : agg ? "点击左上角「全部开始」或在左侧分别开启单台设备抓包。" : "点击左上角「开始抓包」，或调整上方筛选条件。"}</p>
        ${filtered ? `<button class="btn btn-sm" id="empty-reset-filter" style="margin-top:6px">重置全部过滤条件</button>` : ""}
      </div>`;
    $("#empty-reset-filter", emptyEl)?.addEventListener("click", resetAllFilters);
  } else {
    emptyEl.innerHTML = "";
    const focusSet = new Set(state.filter.focusHosts);
    tbody.innerHTML = list
      .map(flow => {
        const ownerId = flow._deviceId || state.deviceId;
        const ownerName = flow._deviceName || deviceDisplayName(findDevice(ownerId));
        const ownerColor = flow._deviceColor || deviceColor(ownerId);
        const key = flowSelectionKey(flow);
        const checked = state.selectedFlows.has(key);
        const active = isFlowActive(flow);
        const appInfo = resolveAppName(flow.uid, ownerId);
        const totalBytes = (flow.req_size || 0) + (flow.res_size || 0);
        const typeTag = shortContentType(flow.content_type);
        const durClass = flow.duration_ms >= 2000 ? "latency-very-slow" : flow.duration_ms >= 800 ? "latency-slow" : "muted";
        const host = flow.host || "";
        const path = flow.path || "/";
        const displayUrl = flow.url || `${host}${path}`;
        const focusedDot = focusSet.has(host) ? `<span class="host-focused-mark" title="已聚焦域名"></span>` : "";
        const badges = [
          flow._marker ? `<span class="micro-tag" style="background:rgba(251,191,36,.18);color:#f59e0b" title="${escapeHtml(flow._comment || "已星标")}">★</span>` : "",
          flow._comment ? `<span class="micro-tag" title="${escapeHtml(flow._comment)}">${escapeHtml(flow._comment.slice(0, 12))}</span>` : "",
          flow.rewritten ? `<span class="micro-tag rewrite" title="命中规则：${escapeHtml(flow.matched_rule || "重写")}">重写</span>` : "",
          flow.ws_frame_count > 0 ? `<span class="micro-tag ws" title="WebSocket 帧数">WS·${flow.ws_frame_count}</span>` : "",
        ].join("");

        return `
          <tr data-flow-id="${flow.id}" data-device-id="${escapeHtml(ownerId)}" class="${active ? "active" : ""}">
            <td class="col-check"><input data-flow-check type="checkbox" value="${escapeHtml(key)}" ${checked ? "checked" : ""} /></td>
            <td class="col-device" title="${escapeHtml(ownerName)}"><span class="device-cell-tag"><span class="device-color-dot" style="background:${escapeHtml(ownerColor)}"></span><span>${escapeHtml(ownerName)}</span></span></td>
            <td class="col-method"><span class="method-badge ${methodClass(flow.method)}">${escapeHtml(flow.method || "GET")}</span></td>
            <td class="col-status"><span class="status-badge ${statusClass(flow)}">${flow.error ? "ERR" : flow.status || "···"}</span></td>
            <td class="col-url" title="${escapeHtml(displayUrl)}">
              <div class="url-cell">
                ${focusedDot}
                <div class="url-text">
                  <span class="url-host">${escapeHtml(host)}</span><span class="url-path">${escapeHtml(path)}</span>
                </div>
                ${badges}
              </div>
            </td>
            <td class="col-app app-cell" title="${escapeHtml(appInfo.title)}">${escapeHtml(appInfo.label)}</td>
            <td class="col-type">${typeTag ? `<span class="type-tag">${typeTag}</span>` : `<span class="muted">-</span>`}</td>
            <td class="col-size tabular muted">${formatBytes(totalBytes)}</td>
            <td class="col-time-ms tabular ${durClass}">${formatDuration(flow.duration_ms)}</td>
            <td class="col-at tabular muted">${formatTime(flow.timestamp_ms)}</td>
          </tr>`;
      })
      .join("");
  }

  const totalBytesAll = list.reduce((acc, f) => acc + (f.req_size || 0) + (f.res_size || 0), 0);
  const statsLeft = $("#flow-stats-left");
  if (statsLeft) {
    const totalCount = state.totalFlows || (agg ? list.length : state.capture.flowCount || list.length);
    const scopePrefix = agg ? `聚合 ${getIncludedDevices().length} 台设备 · ` : "";
    statsLeft.innerHTML = `${scopePrefix}显示 <strong class="tabular">${list.length}</strong> / ${totalCount} 条记录 · 合计 <span class="tabular">${formatBytes(totalBytesAll)}</span>`;
  }
  updateBatchBarUi();
}

function updateBatchBarUi() {
  const bar = $("#batch-bar");
  const count = $("#batch-count");
  const selectAll = $("#select-all-flows");
  if (bar && count) {
    bar.classList.toggle("visible", state.selectedFlows.size > 0);
    count.textContent = `已选 ${state.selectedFlows.size} 条`;
  }
  if (selectAll) {
    selectAll.checked = state.flows.length > 0 && state.selectedFlows.size >= state.flows.length;
  }
}

/* ==================== FLOW INSPECTOR ==================== */
async function selectFlow(id, deviceId = state.deviceId) {
  const ownerId = deviceId || state.deviceId;
  state.activeFlowRef = { deviceId: ownerId, id };
  state.inspectorLoading = true;
  state.bodyFind = "";
  $$("#flow-tbody tr").forEach(tr => {
    const match = Number(tr.dataset.flowId) === id && (tr.dataset.deviceId || state.deviceId) === ownerId;
    tr.classList.toggle("active", match);
  });
  renderInspector();

  const dev = findDevice(ownerId) || getCurrentDevice();
  try {
    const detail = await apiForDevice(dev, `/flows/${id}?decode=true`);
    if (!state.activeFlowRef || state.activeFlowRef.id !== id || state.activeFlowRef.deviceId !== ownerId) return;
    detail._deviceId = ownerId;
    detail._deviceName = deviceDisplayName(dev);
    detail._deviceColor = dev.color || DEVICE_COLORS[0];
    state.activeFlowDetail = detail;
    state.inspectorLoading = false;
    if (state.inspectorTab === "ws" && !(detail.ws_frames && detail.ws_frames.length)) {
      state.inspectorTab = "overview";
    }
    renderInspector();
  } catch (err) {
    if (state.activeFlowRef?.id === id && state.activeFlowRef?.deviceId === ownerId) {
      state.inspectorLoading = false;
      toast(err.message, "error");
    }
  }
}

function closeInspector() {
  state.activeFlowRef = null;
  state.activeFlowDetail = null;
  $$("#flow-tbody tr.active").forEach(tr => tr.classList.remove("active"));
  renderInspector();
}

function renderInspector() {
  const pane = $("#inspector-pane");
  const resizer = $("#split-resizer");
  const split = $(".split-pane");
  if (!pane || !resizer) return;

  if (!state.activeFlowRef) {
    pane.classList.add("hidden");
    resizer.classList.add("hidden");
    split?.classList.remove("inspector-open");
    pane.innerHTML = "";
    return;
  }

  pane.classList.remove("hidden");
  resizer.classList.remove("hidden");
  split?.classList.add("inspector-open");
  pane.style.width = `${state.inspectorWidth}px`;

  const detailMatches = state.activeFlowDetail &&
    state.activeFlowDetail.id === state.activeFlowRef.id &&
    (state.activeFlowDetail._deviceId || state.deviceId) === state.activeFlowRef.deviceId;

  if (state.inspectorLoading && !detailMatches) {
    pane.innerHTML = `
      <div class="inspector-header">
        <div class="inspector-top-row" style="justify-content:space-between">
          <strong>加载流量详情 #${state.activeFlowRef.id}…</strong>
          <button class="btn btn-ghost btn-icon-sm" id="insp-close">${icon("x")}</button>
        </div>
      </div>
      <div class="empty"><p>正在读取请求与响应内容…</p></div>`;
    $("#insp-close").onclick = closeInspector;
    return;
  }

  const flow = state.activeFlowDetail;
  if (!flow) return;
  const ownerId = flow._deviceId || state.deviceId;
  const ownerDev = findDevice(ownerId) || getCurrentDevice();
  const ownerName = flow._deviceName || deviceDisplayName(ownerDev);
  const ownerColor = flow._deviceColor || ownerDev.color || DEVICE_COLORS[0];
  const wsCount = (flow.ws_frames || []).length;
  const showDeviceBadge = loadDevices().length >= 2;

  pane.innerHTML = `
    <div class="inspector-header">
      <div class="inspector-top-row">
        <span class="method-badge ${methodClass(flow.method)}">${escapeHtml(flow.method)}</span>
        <span class="status-badge ${statusClass(flow)}">${flow.error ? "ERR" : flow.status || "-"}</span>
        ${showDeviceBadge ? `<button class="device-cell-tag" id="insp-jump-dev" style="cursor:pointer" title="点击切换到 ${escapeHtml(ownerName)}"><span class="device-color-dot" style="background:${escapeHtml(ownerColor)}"></span><span>${escapeHtml(ownerName)}</span></button>` : ""}
        <span class="muted tabular" style="font-size:12px">${formatDuration(flow.duration_ms)}</span>
        <span class="muted tabular" style="font-size:12px">· ${formatBytes((flow.req_size || 0) + (flow.res_size || 0))}</span>
        <button class="btn btn-ghost btn-icon-sm" id="insp-close" style="margin-left:auto" title="关闭详情 (Esc)">${icon("x")}</button>
      </div>
      <div class="inspector-url" title="完整请求地址">${escapeHtml(flow.url || `${flow.host}${flow.path}`)}</div>
      <div class="inspector-actions">
        <button class="btn btn-xs btn-primary" id="insp-replay">${icon("send", "ico-sm")} 编辑重放</button>
        <button class="btn btn-xs ${flow.marker ? "btn-warn" : ""}" id="insp-star">${icon("bookmark", "ico-sm")} ${flow.marker ? "已星标" : "星标"}</button>
        <button class="btn btn-xs" id="insp-comment">${icon("code", "ico-sm")} 备注</button>
        <button class="btn btn-xs" id="insp-curl">${icon("terminal", "ico-sm")} 复制 cURL</button>
        <button class="btn btn-xs" id="insp-copy-url">${icon("copy", "ico-sm")} 复制 URL</button>
        <button class="btn btn-xs" id="insp-focus-host" title="仅显示此域名的请求">${icon("target", "ico-sm")} 聚焦域名</button>
        <button class="btn btn-xs" id="insp-exclude-host" title="排除此域名的请求">${icon("eyeOff", "ico-sm")} 排除域名</button>
        <button class="btn btn-xs" id="insp-mk-rewrite">${icon("sliders", "ico-sm")} 建重写</button>
        <button class="btn btn-xs" id="insp-mk-bp">${icon("zap", "ico-sm")} 建断点</button>
      </div>
    </div>

    <div class="inspector-tabs">
      <button class="itab ${state.inspectorTab === "overview" ? "active" : ""}" data-itab="overview">概览</button>
      <button class="itab ${state.inspectorTab === "request" ? "active" : ""}" data-itab="request">请求 <span class="muted tabular">(${(flow.req_headers || []).length})</span></button>
      <button class="itab ${state.inspectorTab === "response" ? "active" : ""}" data-itab="response">响应 <span class="muted tabular">(${(flow.res_headers || []).length})</span></button>
      ${wsCount > 0 ? `<button class="itab ${state.inspectorTab === "ws" ? "active" : ""}" data-itab="ws">WebSocket <span class="pill pill-violet">${wsCount}</span></button>` : ""}
    </div>

    <div class="inspector-body" id="inspector-body">
      ${renderInspectorTabContent(flow)}
    </div>
  `;

  $("#insp-close").onclick = closeInspector;
  $("#insp-jump-dev", pane)?.addEventListener("click", () => switchDevice(ownerId, { forceMount: true }));
  $("#insp-replay").onclick = () => openReplayStudio(flow);
  $("#insp-star").onclick = () => saveFlowAnnotation(flow, !flow.marker, flow.comment || "");
  $("#insp-comment").onclick = () => openAnnotationModal(flow);
  $("#insp-curl").onclick = () => copyText(buildCurlCommand(flow), "已复制 cURL 命令");
  $("#insp-copy-url").onclick = () => copyText(flow.url || "", "已复制 URL");
  $("#insp-focus-host").onclick = () => focusHostFilter(flow.host);
  $("#insp-exclude-host").onclick = () => excludeHostFilter(flow.host);
  $("#insp-mk-rewrite").onclick = () => {
    openRuleEditorModal("rewrite", null, {
      name: `重写 ${flow.host}${flow.path.split("?")[0]}`.slice(0, 60),
      url_pattern: `${flow.host}${flow.path.split("?")[0]}`,
      method: flow.method || "",
      action_type: "map_local",
      mock_status: flow.status || 200,
      mock_content_type: (flow.content_type || "application/json").split(";")[0].trim(),
      mock_body: flow.res_body_text || "",
    }, ownerId);
  };
  $("#insp-mk-bp").onclick = () => {
    openRuleEditorModal("breakpoint", null, {
      name: `断点 ${flow.host}${flow.path.split("?")[0]}`.slice(0, 60),
      url_pattern: `${flow.host}${flow.path.split("?")[0]}`,
      method: flow.method || "",
      phase: "both",
    }, ownerId);
  };

  $$(".itab", pane).forEach(btn => {
    btn.onclick = () => {
      state.inspectorTab = btn.dataset.itab;
      state.bodyFind = "";
      renderInspector();
    };
  });

  bindInspectorBodyEvents(flow);
}

function renderInspectorTabContent(flow) {
  if (state.inspectorTab === "overview") {
    const ownerId = flow._deviceId || state.deviceId;
    const ownerName = flow._deviceName || deviceDisplayName(findDevice(ownerId));
    const appInfo = resolveAppName(flow.uid, ownerId);
    const params = parseQueryParams(flow.url);
    return `
      ${flow.error ? `<div class="notice-banner notice-bad">${icon("alert")}<span><strong>错误：</strong>${escapeHtml(flow.error)}</span></div>` : ""}
      ${flow.rewritten ? `<div class="notice-banner notice-info">${icon("sliders")}<span>此请求已命中重写规则：<strong>${escapeHtml(flow.matched_rule || "已匹配")}</strong></span></div>` : ""}
      ${(flow.marker || flow.comment) ? `<div class="notice-banner notice-warn">${icon("bookmark")}<span>${flow.marker ? "<strong>★ 已星标</strong> " : ""}${escapeHtml(flow.comment || "")}</span></div>` : ""}

      <section class="insp-section">
        <div class="insp-section-head"><span>基本信息</span><span class="muted mono">#${flow.id}</span></div>
        <table class="kv-table">
          ${loadDevices().length >= 2 ? `<tr><th>来源设备</th><td>${escapeHtml(ownerName)}</td></tr>` : ""}
          <tr><th>URL</th><td>${escapeHtml(flow.url)}</td></tr>
          <tr><th>方法 / 协议</th><td>${escapeHtml(flow.method)} · ${escapeHtml(flow.protocol || "HTTP/1.1")} (${escapeHtml(flow.scheme || "https")})</td></tr>
          <tr><th>状态码</th><td>${flow.error ? "ERR" : flow.status}</td></tr>
          <tr><th>远程地址</th><td>${escapeHtml(flow.remote_addr || `${flow.host}:${flow.port}`)}</td></tr>
          <tr><th>来源应用</th><td>${escapeHtml(appInfo.label)} <span class="muted">(UID ${flow.uid})</span></td></tr>
          <tr><th>Content-Type</th><td>${escapeHtml(flow.content_type || "-")}</td></tr>
          <tr><th>请求 / 响应大小</th><td>${formatBytes(flow.req_size)} / ${formatBytes(flow.res_size)}</td></tr>
          <tr><th>总耗时</th><td>${formatDuration(flow.duration_ms)}</td></tr>
          <tr><th>开始时间</th><td>${formatDateTime(flow.timestamp_ms)}</td></tr>
        </table>
      </section>

      ${params.length ? `
        <section class="insp-section">
          <div class="insp-section-head">
            <span>Query 参数 (${params.length})</span>
            <button class="btn btn-xs btn-ghost" data-copy-query>${icon("copy", "ico-sm")} 复制 JSON</button>
          </div>
          <table class="kv-table">
            ${params.map(([k, v]) => `<tr><th>${escapeHtml(k)}</th><td>${escapeHtml(v)}</td></tr>`).join("")}
          </table>
        </section>
      ` : ""}
    `;
  }

  if (state.inspectorTab === "request") {
    return renderHeadersAndBodySection({
      kind: "req",
      headers: flow.req_headers || [],
      bodyText: flow.req_body_text || "",
      bodyBase64: flow.req_body_base64 || "",
      decodedPreview: flow.decoded_req_preview || null,
      isBinary: flow.req_is_binary,
      truncated: flow.req_text_truncated,
      contentType: (flow.req_headers || []).find(([k]) => k.toLowerCase() === "content-type")?.[1] || "",
      size: flow.req_size,
    });
  }

  if (state.inspectorTab === "response") {
    return renderHeadersAndBodySection({
      kind: "res",
      headers: flow.res_headers || [],
      bodyText: flow.res_body_text || "",
      bodyBase64: flow.res_body_base64 || "",
      decodedPreview: flow.decoded_res_preview || null,
      isBinary: flow.res_is_binary,
      truncated: flow.res_text_truncated,
      contentType: flow.content_type || (flow.res_headers || []).find(([k]) => k.toLowerCase() === "content-type")?.[1] || "",
      size: flow.res_size,
    });
  }

  if (state.inspectorTab === "ws") {
    const frames = flow.ws_frames || [];
    if (!frames.length) return `<div class="empty"><p>暂无 WebSocket 帧数据</p></div>`;
    return frames
      .map(frame => {
        const isSend = String(frame.direction).toLowerCase() === "send";
        const { formatted, isJson } = tryFormatBody(frame.payload_text || "", true);
        const rendered = isJson ? highlightJson(formatted) : escapeHtml(formatted || "(空帧)");
        return `
          <div class="ws-frame">
            <div class="ws-frame-head">
              <span class="pill ${isSend ? "pill-accent" : "pill-good"}">${isSend ? "↑ SEND" : "↓ RECV"}</span>
              <span class="pill">${escapeHtml(frame.opcode || "text")}</span>
              <span class="muted tabular">${formatBytes(frame.size)}</span>
              <span class="muted tabular" style="margin-left:auto">${formatTime(frame.timestamp_ms)}</span>
            </div>
            <pre class="code-viewer" style="max-height:220px">${rendered}</pre>
          </div>`;
      })
      .join("");
  }
  return "";
}

function renderHeadersAndBodySection({ kind, headers, bodyText, bodyBase64, decodedPreview, isBinary, truncated, contentType, size }) {
  const titlePrefix = kind === "req" ? "请求" : "响应";
  const isImage = String(contentType).toLowerCase().startsWith("image/") && bodyBase64;
  const effectiveText = (decodedPreview && decodedPreview.json) ? decodedPreview.json : bodyText;
  const { formatted, isJson } = tryFormatBody(effectiveText, state.bodyPretty);
  let bodyHtml = isJson ? highlightJson(formatted) : escapeHtml(formatted);
  if (state.bodyFind) bodyHtml = highlightSearchHtml(bodyHtml, state.bodyFind);

  return `
    <section class="insp-section">
      <div class="insp-section-head">
        <span>${titlePrefix}头 (${headers.length})</span>
        <button class="btn btn-xs btn-ghost" data-copy-headers="${kind}">${icon("copy", "ico-sm")} 复制全部</button>
      </div>
      ${headers.length
        ? `<table class="kv-table">${headers.map(([k, v]) => `<tr><th>${escapeHtml(k)}</th><td>${escapeHtml(v)}</td></tr>`).join("")}</table>`
        : `<div class="muted" style="padding:12px;font-size:12px">无${titlePrefix}头</div>`}
    </section>

    <section class="insp-section">
      <div class="insp-section-head" style="flex-wrap:wrap">
        <span>${titlePrefix}体 <span class="muted tabular" style="font-weight:400">(${formatBytes(size)})</span>${decodedPreview?.format ? ` <span class="pill pill-accent" style="margin-left:4px">${escapeHtml(decodedPreview.format)}</span>` : ""}</span>
        <div class="body-toolbar">
          ${effectiveText ? `<input class="field body-find" id="insp-body-find" placeholder="文内搜索…" value="${escapeHtml(state.bodyFind)}" />` : ""}
          ${effectiveText ? `<button class="btn btn-xs ${state.bodyPretty ? "btn-primary" : ""}" id="insp-toggle-pretty">${icon("code", "ico-sm")} 美化</button>` : ""}
          ${effectiveText ? `<button class="btn btn-xs ${state.bodyWrap ? "btn-primary" : ""}" id="insp-toggle-wrap">换行</button>` : ""}
          ${effectiveText ? `<button class="btn btn-xs" id="insp-copy-body">${icon("copy", "ico-sm")} 复制</button>` : ""}
          ${(effectiveText || bodyBase64) ? `<button class="btn btn-xs" id="insp-dl-body">${icon("download", "ico-sm")} 下载</button>` : ""}
        </div>
      </div>

      ${decodedPreview?.note ? `<div class="notice-banner notice-info" style="margin:10px 10px 0">${icon("code")}<span>${escapeHtml(decodedPreview.note)}</span></div>` : ""}
      ${truncated ? `<div class="notice-banner notice-warn" style="margin:10px 10px 0">${icon("alert")}<span>内容较大，文本预览已截断。</span></div>` : ""}

      ${isImage
        ? `<div class="image-preview-box"><img src="data:${escapeHtml(contentType.split(";")[0])};base64,${bodyBase64}" alt="响应图片预览" /></div>`
        : effectiveText
          ? `<pre class="code-viewer ${state.bodyWrap ? "" : "nowrap"}" id="insp-body-code">${bodyHtml}</pre>`
          : isBinary && bodyBase64
            ? `<div class="muted" style="padding:16px;font-size:12px">二进制内容 (${formatBytes(size)})，可点击右上角「下载」保存原始文件。</div>`
            : `<div class="muted" style="padding:16px;font-size:12px">(${titlePrefix}体为空)</div>`}
    </section>
  `;
}

function bindInspectorBodyEvents(flow) {
  const pane = $("#inspector-pane");
  if (!pane) return;

  $("[data-copy-query]", pane)?.addEventListener("click", () => {
    const obj = Object.fromEntries(parseQueryParams(flow.url));
    copyText(JSON.stringify(obj, null, 2), "已复制 Query 参数 JSON");
  });

  $$("[data-copy-headers]", pane).forEach(btn => {
    btn.onclick = () => {
      const list = btn.dataset.copyHeaders === "req" ? flow.req_headers : flow.res_headers;
      copyText(headersToText(list), "已复制全部 Header");
    };
  });

  const isReq = state.inspectorTab === "request";
  const decoded = isReq ? flow.decoded_req_preview : flow.decoded_res_preview;
  const rawText = (decoded && decoded.json) ? decoded.json : (isReq ? flow.req_body_text || "" : flow.res_body_text || "");
  const rawB64 = isReq ? flow.req_body_base64 || "" : flow.res_body_base64 || "";

  $("#insp-toggle-pretty", pane)?.addEventListener("click", () => {
    state.bodyPretty = !state.bodyPretty;
    renderInspector();
  });
  $("#insp-toggle-wrap", pane)?.addEventListener("click", () => {
    state.bodyWrap = !state.bodyWrap;
    renderInspector();
  });
  $("#insp-copy-body", pane)?.addEventListener("click", () => {
    const { formatted } = tryFormatBody(rawText, state.bodyPretty);
    copyText(formatted || rawText, "已复制内容");
  });
  $("#insp-dl-body", pane)?.addEventListener("click", () => {
    const blob = rawB64
      ? new Blob([base64ToUint8Array(rawB64)], { type: flow.content_type || "application/octet-stream" })
      : new Blob([rawText], { type: "text/plain;charset=utf-8" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = `flow_${flow.id}_${isReq ? "req" : "res"}.bin`;
    a.click();
    URL.revokeObjectURL(a.href);
  });
  const findInput = $("#insp-body-find", pane);
  if (findInput) {
    findInput.oninput = () => {
      state.bodyFind = findInput.value;
      const codeEl = $("#insp-body-code", pane);
      if (!codeEl) return;
      const { formatted, isJson } = tryFormatBody(rawText, state.bodyPretty);
      let html = isJson ? highlightJson(formatted) : escapeHtml(formatted);
      if (state.bodyFind) html = highlightSearchHtml(html, state.bodyFind);
      codeEl.innerHTML = html;
    };
  }
}

/* ==================== REPLAY STUDIO ==================== */
function openReplayStudio(flow) {
  const ownerId = flow._deviceId || state.deviceId;
  const ownerDev = findDevice(ownerId) || getCurrentDevice();
  const multi = loadDevices().length >= 2;
  openModal({
    title: multi ? `重放工作室 · ${deviceDisplayName(ownerDev)}` : "重放工作室",
    size: "modal-xl",
    body: `
      <div class="replay-grid">
        <form id="replay-form" class="replay-col">
          ${multi ? `
            <label class="field-group">
              <span class="field-label">执行重放的设备</span>
              <select class="select" name="targetDeviceId" id="replay-target-dev">
                ${loadDevices().filter(d => d.token).map(d => `<option value="${escapeHtml(d.deviceId)}" ${d.deviceId === ownerId ? "selected" : ""}>${escapeHtml(deviceDisplayName(d))} (${escapeHtml(d.address.replace(/^https?:\/\//, ""))})</option>`).join("")}
              </select>
            </label>
          ` : ""}
          <div style="display:grid;grid-template-columns:110px 1fr;gap:8px">
            <label class="field-group">
              <span class="field-label">方法</span>
              <select class="select mono" name="method">
                ${["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"]
                  .map(m => `<option value="${m}" ${m === (flow.method || "GET").toUpperCase() ? "selected" : ""}>${m}</option>`)
                  .join("")}
              </select>
            </label>
            <label class="field-group">
              <span class="field-label">目标 URL</span>
              <input class="field mono" name="url" required value="${escapeHtml(flow.url || "")}" />
            </label>
          </div>
          <label class="field-group">
            <span class="field-label">请求头 <span class="field-hint">每行 Name: Value</span></span>
            <textarea class="area mono" name="headers" rows="7">${escapeHtml(headersToText(flow.req_headers || []))}</textarea>
          </label>
          <label class="field-group">
            <span class="field-label">
              <span>请求体</span>
              <button class="btn btn-xs btn-ghost" type="button" id="replay-fmt-json">${icon("code", "ico-sm")} 格式化 JSON</button>
            </span>
            <textarea class="area mono" name="body" rows="8">${escapeHtml(flow.req_body_text || "")}</textarea>
          </label>
        </form>

        <div class="replay-col" id="replay-result-pane">
          <div class="insp-section" style="flex:1;display:flex;flex-direction:column">
            <div class="insp-section-head">
              <span>响应结果</span>
              <span class="muted" id="replay-meta">尚未发送</span>
            </div>
            <div id="replay-output" style="padding:14px;flex:1;overflow:auto">
              <div class="empty" style="padding:36px 10px">
                ${icon("send", "ico-lg")}
                <strong>准备就绪</strong>
                <p>修改左侧请求参数后，点击右下角「发送重放」通过手机网络发起请求。</p>
              </div>
            </div>
          </div>
        </div>
      </div>
    `,
    footer: `
      <button class="btn" type="button" data-close>关闭</button>
      <button class="btn btn-primary" type="submit" form="replay-form" id="replay-send-btn">${icon("send", "ico-sm")} 发送重放</button>
    `,
    onMount(modal) {
      $("#replay-fmt-json", modal).onclick = () => {
        const ta = $("[name=body]", modal);
        try {
          ta.value = JSON.stringify(JSON.parse(ta.value), null, 2);
          toast("JSON 已格式化", "success");
        } catch {
          toast("当前内容不是有效的 JSON", "warn");
        }
      };

      $("#replay-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#replay-send-btn", modal);
        const meta = $("#replay-meta", modal);
        const output = $("#replay-output", modal);
        btn.disabled = true;
        meta.textContent = "请求发送中…";
        output.innerHTML = `<div class="empty" style="padding:36px 10px"><p>正在等待上游响应…</p></div>`;

        try {
          const headers = parseHeaderLines(data.get("headers"));
          const bodyText = String(data.get("body") || "");
          const bodyBase64 = bodyText === (flow.req_body_text || "") && flow.req_body_base64
            ? flow.req_body_base64
            : utf8ToBase64(bodyText);

          const chosenDevId = data.get("targetDeviceId") || ownerId;
          const targetDev = findDevice(chosenDevId) || ownerDev;
          const res = await apiForDevice(targetDev, "/replay", {
            method: "POST",
            body: json({
              method: data.get("method"),
              url: data.get("url"),
              headers,
              body_base64: bodyBase64,
            }),
          });

          const sCls = statusClass({ status: res.status, error: res.error });
          meta.innerHTML = `<span class="status-badge ${sCls}">${res.error ? "ERR" : res.status}</span> <span class="tabular" style="margin-left:6px">${formatDuration(res.duration_ms)}</span>`;

          const { formatted, isJson } = tryFormatBody(res.res_body_text || "", true);
          const rendered = isJson ? highlightJson(formatted) : escapeHtml(formatted || "(空响应体)");
          output.innerHTML = `
            ${res.error ? `<div class="notice-banner notice-bad" style="margin-bottom:10px">${icon("alert")}<span>${escapeHtml(res.error)}</span></div>` : ""}
            <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px">
              <strong style="font-size:12px">响应头 (${(res.res_headers || []).length})</strong>
              <button class="btn btn-xs btn-ghost" id="replay-copy-res">${icon("copy", "ico-sm")} 复制响应体</button>
            </div>
            <div style="max-height:130px;overflow:auto;border:1px solid var(--line);border-radius:7px;margin-bottom:10px">
              <table class="kv-table">${(res.res_headers || []).map(([k, v]) => `<tr><th>${escapeHtml(k)}</th><td>${escapeHtml(v)}</td></tr>`).join("") || `<tr><td class="muted">无响应头</td></tr>`}</table>
            </div>
            <strong style="font-size:12px;display:block;margin-bottom:6px">响应体</strong>
            <pre class="code-viewer" style="border:1px solid var(--line);border-radius:7px;max-height:280px">${rendered}</pre>
          `;
          $("#replay-copy-res", modal).onclick = () => copyText(formatted || res.res_body_text || "", "已复制响应体");
          toast("重放完成", "success");
        } catch (err) {
          meta.textContent = "失败";
          output.innerHTML = `<div class="notice-banner notice-bad">${icon("alert")}<span>${escapeHtml(err.message)}</span></div>`;
        } finally {
          btn.disabled = false;
        }
      };
    },
  });
}

/* ==================== CAPTURE CONFIG, NETWORK, DIAGNOSTICS & ANNOTATIONS ==================== */
async function saveFlowAnnotation(flow, marked, comment) {
  const ownerId = flow._deviceId || state.deviceId;
  const dev = findDevice(ownerId) || getCurrentDevice();
  const marker = marked ? ":star:" : "";
  const cleanComment = String(comment || "").trim();
  try {
    await apiForDevice(dev, "/annotations", {
      method: "PUT",
      body: json({ id: flow.id, timestampMs: flow.timestamp_ms || 0, marker, comment: cleanComment }),
    });
    if (state.activeFlowDetail && state.activeFlowDetail.id === flow.id && (state.activeFlowDetail._deviceId || state.deviceId) === ownerId) {
      state.activeFlowDetail.marker = marker;
      state.activeFlowDetail.comment = cleanComment;
      renderInspector();
    }
    await loadFlows(true);
    toast(marked || cleanComment ? "已保存星标/备注（已与手机同步）" : "已清除标注", "success");
  } catch (err) {
    toast(err.message, "error");
  }
}

function openAnnotationModal(flow) {
  const isStarred = Boolean(flow.marker || flow._marker);
  const currentComment = flow.comment ?? flow._comment ?? "";
  openModal({
    title: `标注流量 #${flow.id}`,
    body: `
      <form id="annotation-form" class="form-grid">
        <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:10px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
          <div>
            <strong style="font-size:13px">★ 星标收藏</strong>
            <div class="muted" style="font-size:11.5px;margin-top:2px">可在手机 App、Web 和 MCP 中用 <code>~marked</code> 筛选</div>
          </div>
          <label class="switch">
            <input type="checkbox" name="marked" ${isStarred ? "checked" : ""} />
            <span class="switch-track"></span>
          </label>
        </div>
        <label class="field-group wide">
          <span class="field-label">备注</span>
          <input class="field" name="comment" value="${escapeHtml(currentComment)}" placeholder="输入备注，可用 ~comment 检索" maxlength="200" />
        </label>
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="annotation-form">保存</button>
    `,
    onMount(modal) {
      $("#annotation-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const marked = form.elements.namedItem("marked").checked;
        const comment = form.elements.namedItem("comment").value;
        closeModal();
        await saveFlowAnnotation(flow, marked, comment);
      };
    },
  });
}

async function openDiagnosticsModal() {
  const dev = getCurrentDevice();
  openModal({
    title: `设备诊断 · ${deviceDisplayName(dev)}`,
    size: "modal-lg",
    body: `<div class="empty"><p>正在读取 CA 证书、LSPosed 与自动放行域名状态…</p></div>`,
    footer: `<button class="btn btn-primary" type="button" data-close>关闭</button>`,
    async onMount(modal) {
      const renderDiag = async () => {
        const body = $(".modal-body", modal);
        try {
          const d = await apiForDevice(dev, "/diagnostics");
          const ca = d.caInfo || {};
          const autoHosts = d.autoBypassHosts || [];
          body.innerHTML = `
            <div style="display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-bottom:12px">
              <div class="insp-section" style="padding:10px;margin:0"><div class="muted" style="font-size:11px">Root</div><strong>${d.rootAvailable ? "已授权" : "未就绪"}</strong></div>
              <div class="insp-section" style="padding:10px;margin:0"><div class="muted" style="font-size:11px">Daemon</div><strong>${d.daemonOnline ? `v${escapeHtml(d.daemonVersion || "?")}` : "离线"}</strong></div>
              <div class="insp-section" style="padding:10px;margin:0"><div class="muted" style="font-size:11px">系统 CA</div><strong>${d.caSystemReady ? "已安装" : "未就绪"}</strong></div>
              <div class="insp-section" style="padding:10px;margin:0"><div class="muted" style="font-size:11px">LSPosed</div><strong>${d.lsposedActive ? "已激活" : "未激活"}</strong></div>
            </div>
            <section class="insp-section">
              <div class="insp-section-head"><span>HTTPS 调试 CA 证书</span><span class="muted">Protobuf 协议文件：${d.protobufSchemaFiles || 0}</span></div>
              <table class="kv-table">
                <tr><th>安装状态</th><td>${escapeHtml(d.caSystemDetails || "-")}</td></tr>
                <tr><th>Subject</th><td>${escapeHtml(ca.subject || "-")}</td></tr>
                <tr><th>Hash 文件名</th><td class="mono">${escapeHtml(ca.subject_hash_name || "-")}</td></tr>
                <tr><th>SHA-256 指纹</th><td class="mono">${escapeHtml(ca.sha256_fingerprint || "-")}</td></tr>
                <tr><th>有效期</th><td>${escapeHtml(ca.not_before || "-")} ~ ${escapeHtml(ca.not_after || "-")}</td></tr>
                <tr><th>在线远程会话数</th><td>${d.activeSessions ?? 1}</td></tr>
              </table>
            </section>
            <section class="insp-section">
              <div class="insp-section-head">
                <span>本次会话自动放行域名 (${autoHosts.length})</span>
                ${autoHosts.length ? `<button class="btn btn-xs btn-danger" type="button" id="diag-clear-ab">一键清除</button>` : ""}
              </div>
              ${autoHosts.length
                ? `<div style="padding:10px;display:flex;flex-wrap:wrap;gap:6px">${autoHosts.map(h => `<span class="pill mono">${escapeHtml(h)}</span>`).join("")}</div>`
                : `<div class="muted" style="padding:12px;font-size:12px">暂无因客户端证书校验失败而自动放行的域名。</div>`}
            </section>
          `;
          $("#diag-clear-ab", body)?.addEventListener("click", async () => {
            await apiForDevice(dev, "/bypass/auto", { method: "DELETE" });
            toast("已清除自动放行域名", "success");
            await renderDiag();
          });
        } catch (err) {
          body.innerHTML = `<div class="notice-banner notice-bad">${icon("alert")}<span>${escapeHtml(err.message)}</span></div>`;
        }
      };
      await renderDiag();
    },
  });
}

async function openCaptureConfigModal() {
  const c = state.capture;
  let net = { upstreamProxy: { enabled: false, scheme: "http", host: "", port: 7890, username: "", password: "" }, hostMappingsText: "", ignoreUpstreamTlsErrors: false };
  try {
    net = await api("/network");
  } catch {
    // Fallback to defaults if device runs older gateway.
  }
  const up = net.upstreamProxy || { enabled: false, scheme: "http", host: "", port: 7890, username: "", password: "" };
  openModal({
    title: "抓包与上游网络配置",
    size: "modal-lg",
    body: `
      <form id="capture-config-form" class="form-grid">
        <label class="field-group">
          <span class="field-label">抓包模式</span>
          <select class="select" name="mode" id="cfg-mode">
            <option value="whitelist">白名单（仅选中应用）</option>
            <option value="blacklist">黑名单（排除选中应用）</option>
            <option value="all">全局（全部应用流量）</option>
          </select>
        </label>
        <label class="field-group">
          <span class="field-label">监听端口范围</span>
          <select class="select" name="portMode" id="cfg-port-mode">
            <option value="standard">标准 HTTP/HTTPS（80 / 443）</option>
            <option value="custom">自定义端口列表</option>
            <option value="all">全部 TCP 端口</option>
          </select>
        </label>
        <label class="field-group wide" id="cfg-custom-ports-wrap">
          <span class="field-label">自定义端口 <span class="field-hint">用逗号或空格分隔（1-65535）</span></span>
          <input class="field mono" name="customPorts" value="${escapeHtml((c.customPorts || [80, 443, 8080, 8443]).join(", "))}" placeholder="80, 443, 8080, 8443" />
        </label>
        <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:10px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
          <div>
            <strong style="font-size:13px">屏蔽 QUIC（UDP 443）</strong>
            <div class="muted" style="font-size:11.5px;margin-top:2px">强制 HTTP/3 应用回退到 HTTPS/TCP，提高解密成功率</div>
          </div>
          <label class="switch">
            <input type="checkbox" name="blockQuic" ${c.blockQuic !== false ? "checked" : ""} />
            <span class="switch-track"></span>
          </label>
        </div>
        <label class="field-group wide">
          <span class="field-label">Bypass 绕过域名 <span class="field-hint">每行一个域名，支持通配符 *（例如 *.bank.com）</span></span>
          <textarea class="area mono" name="bypassHosts" rows="3" placeholder="*.icbc.com.cn&#10;pay.example.com">${escapeHtml((c.bypassHosts || []).join("\n"))}</textarea>
        </label>

        <div class="wide" style="border-top:1px solid var(--line);padding-top:10px;margin-top:4px">
          <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:8px">
            <div>
              <strong style="font-size:13px">上游代理链（HTTP CONNECT / SOCKS5）</strong>
              <div class="muted" style="font-size:11.5px;margin-top:2px">抓包后二次转发至公司代理、科学上网或本地开发代理</div>
            </div>
            <label class="switch">
              <input type="checkbox" name="upEnabled" ${up.enabled ? "checked" : ""} />
              <span class="switch-track"></span>
            </label>
          </div>
          <div class="form-grid">
            <label class="field-group">
              <span class="field-label">代理协议</span>
              <select class="select" name="upScheme" id="cfg-up-scheme">
                <option value="http">HTTP CONNECT</option>
                <option value="socks5">SOCKS5</option>
              </select>
            </label>
            <label class="field-group">
              <span class="field-label">代理端口</span>
              <input class="field mono" name="upPort" value="${escapeHtml(String(up.port || 7890))}" placeholder="7890" />
            </label>
            <label class="field-group wide">
              <span class="field-label">代理主机</span>
              <input class="field mono" name="upHost" value="${escapeHtml(up.host || "")}" placeholder="192.168.1.10 或 127.0.0.1" />
            </label>
            <label class="field-group">
              <span class="field-label">用户名（可选）</span>
              <input class="field mono" name="upUser" value="${escapeHtml(up.username || "")}" />
            </label>
            <label class="field-group">
              <span class="field-label">密码（可选）</span>
              <input class="field mono" type="password" name="upPass" value="${escapeHtml(up.password || "")}" />
            </label>
          </div>
        </div>

        <label class="field-group wide">
          <span class="field-label">自定义 Hosts 映射 <span class="field-hint">每行一条，支持通配符与端口（如 api.example.com -> 192.168.1.50:8443）</span></span>
          <textarea class="area mono" name="hostMappingsText" rows="3" placeholder="api.example.com -> 192.168.1.50:8443&#10;*.dev.local -> 127.0.0.1">${escapeHtml(net.hostMappingsText || "")}</textarea>
        </label>

        <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:10px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
          <div>
            <strong style="font-size:13px">忽略上游自签名/无效 TLS 证书</strong>
            <div class="muted" style="font-size:11.5px;margin-top:2px">仅用于连接内网测试环境自签名服务端，日常抓包建议关闭</div>
          </div>
          <label class="switch">
            <input type="checkbox" name="ignoreUpstreamTlsErrors" ${net.ignoreUpstreamTlsErrors ? "checked" : ""} />
            <span class="switch-track"></span>
          </label>
        </div>
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="capture-config-form" id="cfg-save-btn">保存并应用</button>
    `,
    onMount(modal) {
      const modeSel = $("#cfg-mode", modal);
      const portSel = $("#cfg-port-mode", modal);
      const customWrap = $("#cfg-custom-ports-wrap", modal);
      modeSel.value = c.mode || "whitelist";
      portSel.value = c.portMode || "standard";
      $("#cfg-up-scheme", modal).value = (up.scheme || "http").toLowerCase() === "socks5" ? "socks5" : "http";
      const syncPorts = () => {
        customWrap.style.display = portSel.value === "custom" ? "flex" : "none";
      };
      portSel.onchange = syncPorts;
      syncPorts();

      $("#capture-config-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#cfg-save-btn", modal);
        btn.disabled = true;
        try {
          const ports = String(data.get("customPorts") || "")
            .split(/[ ,;\n]+/)
            .map(Number)
            .filter(n => Number.isInteger(n) && n >= 1 && n <= 65535);
          const payload = {
            mode: data.get("mode"),
            portMode: data.get("portMode"),
            customPorts: [...new Set(ports)],
            blockQuic: form.elements.namedItem("blockQuic").checked,
            bypassHosts: String(data.get("bypassHosts") || "").split("\n").map(x => x.trim()).filter(Boolean),
          };
          const netPayload = {
            upstreamProxy: {
              enabled: form.elements.namedItem("upEnabled").checked,
              scheme: String(data.get("upScheme") || "http"),
              host: String(data.get("upHost") || "").trim(),
              port: Math.min(65535, Math.max(1, Number(data.get("upPort")) || 7890)),
              username: String(data.get("upUser") || "").trim(),
              password: String(data.get("upPass") || ""),
            },
            hostMappingsText: String(data.get("hostMappingsText") || ""),
            ignoreUpstreamTlsErrors: form.elements.namedItem("ignoreUpstreamTlsErrors").checked,
          };
          await api("/network", { method: "PUT", body: json(netPayload) });
          state.capture = await api("/capture", { method: "PUT", body: json(payload) });
          updateCaptureHeaderUi();
          updateSidebarStatus();
          closeModal();
          toast(state.capture.capturing ? "抓包与网络配置已保存并热生效" : "抓包与网络配置已保存", "success");
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

async function openSessionsModal() {
  const dev = getCurrentDevice();
  openModal({
    title: `历史会话归档 · ${deviceDisplayName(dev)}`,
    size: "modal-lg",
    body: `<div class="empty"><p>正在加载历史会话…</p></div>`,
    footer: `<button class="btn btn-primary" type="button" data-close>关闭</button>`,
    async onMount(modal) {
      const renderList = async () => {
        const body = $(".modal-body", modal);
        try {
          const data = await apiForDevice(dev, "/sessions");
          const list = data.sessions || [];
          body.innerHTML = `
            <form id="sess-save-form" class="form-grid" style="margin-bottom:14px">
              <label class="field-group">
                <span class="field-label">归档当前列表为新会话</span>
                <input class="field" name="name" placeholder="输入会话名称（留空自动按时间命名）" maxlength="64" />
              </label>
              <label class="field-group">
                <span class="field-label">备注（可选）</span>
                <input class="field" name="note" placeholder="例如：回归测试 / 某版本登录问题" maxlength="200" />
              </label>
              <div class="wide" style="display:flex;justify-content:space-between;align-items:center">
                <label class="switch" style="font-size:12px"><input type="checkbox" id="sess-replace" checked /><span class="switch-track"></span><span>加载会话时替换当前列表</span></label>
                <button class="btn btn-primary btn-sm" type="submit">${icon("bookmark", "ico-sm")} 归档当前流量</button>
              </div>
            </form>
            <section class="insp-section">
              <div class="insp-section-head"><span>已保存会话 (${list.length})</span></div>
              ${list.length
                ? list.map(s => `
                  <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 12px;border-top:1px solid var(--line)">
                    <div style="min-width:0;flex:1">
                      <div style="font-weight:600;font-size:13px">${escapeHtml(s.name)} <span class="pill" style="margin-left:4px">${escapeHtml(s.source || "capture")}</span></div>
                      <div class="muted" style="font-size:11.5px;margin-top:2px">${s.flow_count} 条 · ${formatBytes(s.size_bytes)} · ${formatDateTime(s.updated_at_ms)}${s.note ? ` · ${escapeHtml(s.note)}` : ""}</div>
                    </div>
                    <div style="display:flex;gap:6px;flex-shrink:0">
                      <button class="btn btn-xs btn-primary" type="button" data-sess-load="${escapeHtml(s.id)}">加载</button>
                      <button class="btn btn-xs" type="button" data-sess-rename="${escapeHtml(s.id)}" data-sess-name="${escapeHtml(s.name)}" data-sess-note="${escapeHtml(s.note || "")}">重命名</button>
                      <button class="btn btn-xs btn-danger" type="button" data-sess-del="${escapeHtml(s.id)}">删除</button>
                    </div>
                  </div>`).join("")
                : `<div class="muted" style="padding:14px;font-size:12px">暂无已归档会话。</div>`}
            </section>
          `;
          $("#sess-save-form", body).onsubmit = async event => {
            event.preventDefault();
            const fd = new FormData(event.currentTarget);
            try {
              const saved = await apiForDevice(dev, "/sessions/save", {
                method: "POST",
                body: json({ name: String(fd.get("name") || "").trim() || null, note: String(fd.get("note") || "").trim() || null }),
              });
              toast(`已归档「${saved.name}」(${saved.flow_count} 条)`, "success");
              await renderList();
            } catch (err) {
              toast(err.message, "error");
            }
          };
          $$("[data-sess-load]", body).forEach(btn => {
            btn.onclick = async () => {
              const replace = Boolean($("#sess-replace", body)?.checked);
              try {
                const res = await apiForDevice(dev, `/sessions/${encodeURIComponent(btn.dataset.sessLoad)}/load`, {
                  method: "POST",
                  body: json({ replace }),
                });
                closeModal();
                await loadCapture(true);
                toast(`已加载会话（${res.loaded} 条）`, "success");
              } catch (err) {
                toast(err.message, "error");
              }
            };
          });
          $$("[data-sess-rename]", body).forEach(btn => {
            btn.onclick = async () => {
              const nextName = window.prompt("输入新的会话名称：", btn.dataset.sessName || "");
              if (nextName === null || !nextName.trim()) return;
              const nextNote = window.prompt("输入备注（可选）：", btn.dataset.sessNote || "");
              try {
                await apiForDevice(dev, `/sessions/${encodeURIComponent(btn.dataset.sessRename)}`, {
                  method: "PUT",
                  body: json({ name: nextName.trim(), note: nextNote === null ? btn.dataset.sessNote : nextNote.trim() }),
                });
                toast("已更新会话信息", "success");
                await renderList();
              } catch (err) {
                toast(err.message, "error");
              }
            };
          });
          $$("[data-sess-del]", body).forEach(btn => {
            btn.onclick = async () => {
              try {
                await apiForDevice(dev, `/sessions/${encodeURIComponent(btn.dataset.sessDel)}`, { method: "DELETE" });
                toast("已删除会话");
                await renderList();
              } catch (err) {
                toast(err.message, "error");
              }
            };
          });
        } catch (err) {
          body.innerHTML = `<div class="notice-banner notice-bad">${icon("alert")}<span>${escapeHtml(err.message)}</span></div>`;
        }
      };
      await renderList();
    },
  });
}

function openImportHarModal() {
  const dev = getCurrentDevice();
  openModal({
    title: `导入 HAR 档案 · ${deviceDisplayName(dev)}`,
    body: `
      <form id="har-import-form" class="form-grid">
        <label class="field-group wide">
          <span class="field-label">选择 .har / .json 文件（最大 24 MiB）</span>
          <input class="field" type="file" id="har-file-input" accept=".har,.json,application/json" required />
        </label>
        <label class="field-group wide">
          <span class="field-label">同时归档为历史会话（可选）</span>
          <input class="field" id="har-save-as" placeholder="留空仅导入当前列表；填写名称将同时保存到历史会话" maxlength="64" />
        </label>
        <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:10px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
          <div>
            <strong style="font-size:13px">替换当前流量列表</strong>
            <div class="muted" style="font-size:11.5px;margin-top:2px">关闭则追加到当前流量之后</div>
          </div>
          <label class="switch">
            <input type="checkbox" id="har-import-replace" checked />
            <span class="switch-track"></span>
          </label>
        </div>
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="har-import-form" id="har-import-btn">导入 HAR</button>
    `,
    onMount(modal) {
      $("#har-import-form", modal).onsubmit = async event => {
        event.preventDefault();
        const file = $("#har-file-input", modal)?.files?.[0];
        if (!file) return;
        const btn = $("#har-import-btn", modal);
        btn.disabled = true;
        try {
          const text = await file.text();
          const replace = $("#har-import-replace", modal).checked;
          const saveAs = $("#har-save-as", modal).value.trim();
          const qs = new URLSearchParams({ replace: String(replace) });
          if (saveAs) qs.set("save_as", saveAs);
          const res = await apiForDevice(dev, `/flows/import/har?${qs.toString()}`, {
            method: "POST",
            body: text,
            timeoutMs: 25000,
          });
          closeModal();
          await loadCapture(true);
          toast(`已导入 ${res.imported} 条 HAR 记录`, "success");
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

function openExportHarModal(defaultScope = "") {
  const agg = isAggregatedMode();
  const hasSel = state.selectedFlows.size > 0;
  const hasFiltered = hasActiveFilters();
  const initialScope = defaultScope || (hasSel ? "selected" : hasFiltered ? "filtered" : "all");
  const totalCount = state.totalFlows || state.capture.flowCount || state.flows.length;

  openModal({
    title: agg ? "导出多设备合并 HAR 档案" : "导出 HAR 抓包档案",
    body: `
      <p class="muted" style="margin:0">${agg ? "将把当前包含的多台在线设备的流量按时间顺序合并为一个标准 HAR 1.2 文件，每条记录的备注中会标注来源设备。" : "导出为标准 HAR 1.2 文件，可直接导入 Chrome DevTools、Charles 或 Proxyman。"}</p>
      <div class="field-group">
        <span class="field-label">导出范围</span>
        <select class="select" id="har-scope">
          <option value="all">${agg ? "全部包含设备的捕获记录" : "全部捕获记录"}（${totalCount} 条）</option>
          <option value="filtered" ${state.flows.length ? "" : "disabled"}>当前筛选结果（${state.flows.length} 条）</option>
          ${hasSel ? `<option value="selected">已勾选记录（${state.selectedFlows.size} 条）</option>` : ""}
        </select>
      </div>
      <div style="display:flex;align-items:center;justify-content:space-between;padding:12px;border:1px solid var(--line);border-radius:10px;background:var(--bg-subtle)">
        <div>
          <strong style="font-size:13px">脱敏敏感信息（推荐）</strong>
          <div class="muted" style="font-size:11.5px;margin-top:2px">自动隐藏 Authorization、Cookie、Token 等敏感请求头和参数</div>
        </div>
        <label class="switch">
          <input type="checkbox" id="har-redact" checked />
          <span class="switch-track"></span>
        </label>
      </div>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="button" id="har-download-btn">${icon("download", "ico-sm")} 导出 .har 文件</button>
    `,
    onMount(modal) {
      const scopeSel = $("#har-scope", modal);
      if ([...scopeSel.options].some(o => o.value === initialScope && !o.disabled)) {
        scopeSel.value = initialScope;
      }
      $("#har-download-btn", modal).onclick = async () => {
        const btn = $("#har-download-btn", modal);
        const redact = $("#har-redact", modal).checked;
        const scope = scopeSel.value;
        btn.disabled = true;
        try {
          let blob;
          let filename;
          if (!agg) {
            const dev = getCurrentDevice();
            let response;
            if (scope === "all") {
              response = await fetch(`${dev.address}${API}/flows/export/har?redact=${redact}`, {
                headers: { Authorization: `Bearer ${dev.token}` },
              });
            } else {
              const refs = scope === "selected"
                ? [...state.selectedFlows].map(parseSelectionKey).map(({ id, timestamp_ms }) => ({ id, timestamp_ms }))
                : state.flows.map(f => ({ id: f.id, timestamp_ms: f.timestamp_ms }));
              response = await fetch(`${dev.address}${API}/flows/export/har?redact=${redact}`, {
                method: "POST",
                headers: { "Content-Type": "application/json", Authorization: `Bearer ${dev.token}` },
                body: json(refs),
              });
            }
            if (!response.ok) throw new Error("HAR 导出失败");
            blob = await response.blob();
            filename = `skynet_${dev.deviceId.slice(0, 8)}_${scope}_${redact ? "redacted_" : ""}${Date.now()}.har`;
          } else {
            // Merge HAR across devices
            const groups = new Map();
            if (scope === "all") {
              for (const dev of getIncludedDevices().filter(d => d.token && getRuntime(d.deviceId).status === "online")) {
                groups.set(dev.deviceId, null);
              }
            } else {
              const items = scope === "selected"
                ? [...state.selectedFlows].map(parseSelectionKey)
                : state.flows.map(f => ({ deviceId: f._deviceId || state.deviceId, id: f.id, timestamp_ms: f.timestamp_ms }));
              for (const it of items) {
                if (!groups.has(it.deviceId)) groups.set(it.deviceId, []);
                groups.get(it.deviceId).push({ id: it.id, timestamp_ms: it.timestamp_ms });
              }
            }
            const mergedEntries = [];
            await Promise.all(
              [...groups.entries()].map(async ([devId, refs]) => {
                const dev = findDevice(devId);
                if (!dev?.token) return;
                const resp = refs === null
                  ? await fetch(`${dev.address}${API}/flows/export/har?redact=${redact}`, {
                      headers: { Authorization: `Bearer ${dev.token}` },
                    })
                  : await fetch(`${dev.address}${API}/flows/export/har?redact=${redact}`, {
                      method: "POST",
                      headers: { "Content-Type": "application/json", Authorization: `Bearer ${dev.token}` },
                      body: json(refs),
                    });
                if (!resp.ok) return;
                const har = await resp.json();
                const name = deviceDisplayName(dev);
                for (const entry of har?.log?.entries || []) {
                  entry.comment = entry.comment ? `[${name}] ${entry.comment}` : `[${name}]`;
                  mergedEntries.push(entry);
                }
              })
            );
            mergedEntries.sort((a, b) => String(a.startedDateTime || "").localeCompare(String(b.startedDateTime || "")));
            const mergedHar = {
              log: {
                version: "1.2",
                creator: { name: "SkyNet Desktop Multi-Device", version: state.appVersion || "1.0" },
                entries: mergedEntries,
              },
            };
            blob = new Blob([JSON.stringify(mergedHar, null, 2)], { type: "application/json;charset=utf-8" });
            filename = `skynet_multi_${groups.size}devs_${scope}_${redact ? "redacted_" : ""}${Date.now()}.har`;
          }

          const link = document.createElement("a");
          link.href = URL.createObjectURL(blob);
          link.download = filename;
          link.click();
          URL.revokeObjectURL(link.href);
          closeModal();
          toast("HAR 文件已导出", "success");
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

/* ==================== CAPTURE ACTIONS & DATA ==================== */
async function loadCapture(refreshFlows = false) {
  const gen = state.viewGeneration;
  if (isAggregatedMode()) {
    await pollAllDevicesStatus();
    if (gen !== state.viewGeneration) return;
    if (refreshFlows) await loadFlows(true);
    return;
  }
  const dev = getCurrentDevice();
  if (!dev.token) {
    updateDeviceStatusBanner();
    return;
  }
  try {
    const cap = await apiForDevice(dev, "/capture");
    if (gen !== state.viewGeneration) return;
    state.capture = cap;
    getRuntime(dev.deviceId).capture = cap;
    updateSidebarStatus();
    renderSidebarDevices();
    updateCaptureHeaderUi();
    updateDeviceStatusBanner();
    if (refreshFlows) {
      await loadFlows(true);
    }
  } catch (err) {
    if (gen === state.viewGeneration && refreshFlows) toast(err.message, "error");
  }
}

async function loadFlows(forceRender = false) {
  const gen = state.viewGeneration;
  if (isAggregatedMode()) {
    await loadAggregatedFlows(forceRender, gen);
    return;
  }
  const dev = getCurrentDevice();
  if (!dev.token) {
    state.flows = [];
    state.totalFlows = 0;
    updateFlowRows();
    return;
  }
  try {
    const result = await apiForDevice(dev, "/flows/filter", {
      method: "POST",
      body: json(state.filter),
    });
    if (gen !== state.viewGeneration) return;
    const devName = deviceDisplayName(dev);
    const devColor = dev.color || DEVICE_COLORS[0];
    const annMap = new Map((result.annotations || []).map(a => [`${a.id}:${a.timestampMs}`, a]));
    const list = (result.flows || []).map(f => {
      const ann = annMap.get(`${f.id}:${f.timestamp_ms || 0}`);
      return {
        ...f,
        _deviceId: dev.deviceId,
        _deviceName: devName,
        _deviceColor: devColor,
        _marker: ann?.marker || "",
        _comment: ann?.comment || "",
      };
    });
    const sig = `${dev.deviceId}|${result.total}|${result.syntaxWarning || ""}|` + list.map(f => `${f.id}:${f.status}:${f.duration_ms}:${f.res_size}:${f.rewritten ? 1 : 0}:${f.ws_frame_count || 0}:${f.error || ""}:${f._marker}:${f._comment}`).join(",");
    const changed = forceRender || sig !== state.flowsSig;

    state.flows = list;
    state.totalFlows = Number(result.total ?? list.length);
    state.syntaxWarning = result.syntaxWarning || "";
    state.topHosts = result.topHosts || [];
    state.capturedApps = result.capturedApps || [];
    const rt = getRuntime(dev.deviceId);
    for (const app of state.capturedApps) {
      if (!rt.appMap.has(app.uid)) {
        rt.appMap.set(app.uid, { uid: app.uid, appName: app.appName, packageName: "", isSystem: false });
      }
    }
    state.appMap = rt.appMap;
    state.flowsSig = sig;

    if (changed) {
      updateFilterUi(false);
      updateFlowRows();
    }
    updateSidebarStatus();
  } catch (err) {
    if (gen === state.viewGeneration && forceRender) toast(err.message, "error");
  }
}

async function loadAggregatedFlows(forceRender, gen) {
  const targets = getIncludedDevices().filter(d => d.token);
  if (!targets.length) {
    state.flows = [];
    state.totalFlows = 0;
    updateFlowRows();
    updateMultiDeviceStrip();
    return;
  }

  const settled = await Promise.allSettled(
    targets.map(async dev => {
      const result = await apiForDevice(dev, "/flows/filter", {
        method: "POST",
        body: json(state.filter),
        timeoutMs: 5000,
        silentAuth: true,
      });
      return { dev, result };
    })
  );
  if (gen !== state.viewGeneration) return;

  const mergedFlows = [];
  let totalAll = 0;
  let syntaxWarning = "";
  const hostCounts = new Map();
  const appCounts = new Map();

  for (const item of settled) {
    if (item.status !== "fulfilled") continue;
    const { dev, result } = item.value;
    const rt = getRuntime(dev.deviceId);
    const devName = deviceDisplayName(dev);
    const devColor = dev.color || DEVICE_COLORS[0];
    totalAll += Number(result.total ?? (result.flows || []).length);
    if (!syntaxWarning && result.syntaxWarning) syntaxWarning = result.syntaxWarning;

    const annMap = new Map((result.annotations || []).map(a => [`${a.id}:${a.timestampMs}`, a]));
    for (const f of result.flows || []) {
      const ann = annMap.get(`${f.id}:${f.timestamp_ms || 0}`);
      mergedFlows.push({
        ...f,
        _deviceId: dev.deviceId,
        _deviceName: devName,
        _deviceColor: devColor,
        _marker: ann?.marker || "",
        _comment: ann?.comment || "",
      });
    }
    for (const h of result.topHosts || []) {
      hostCounts.set(h.host, (hostCounts.get(h.host) || 0) + h.count);
    }
    for (const a of result.capturedApps || []) {
      if (!rt.appMap.has(a.uid)) {
        rt.appMap.set(a.uid, { uid: a.uid, appName: a.appName, packageName: "", isSystem: false });
      }
      const prev = appCounts.get(a.uid);
      if (prev) prev.count += a.count;
      else appCounts.set(a.uid, { uid: a.uid, appName: a.appName, count: a.count });
    }
  }

  const sig = `ALL|${targets.map(d => d.deviceId).join(",")}|${totalAll}|${syntaxWarning}|` +
    mergedFlows.map(f => `${f._deviceId}:${f.id}:${f.status}:${f.duration_ms}:${f.res_size}:${f.ws_frame_count || 0}`).join(",");
  const changed = forceRender || sig !== state.flowsSig;

  state.flows = mergedFlows;
  state.totalFlows = totalAll;
  state.syntaxWarning = syntaxWarning;
  state.topHosts = [...hostCounts.entries()].sort((a, b) => b[1] - a[1]).slice(0, 24).map(([host, count]) => ({ host, count }));
  state.capturedApps = [...appCounts.values()].sort((a, b) => b.count - a.count);
  state.flowsSig = sig;

  if (changed) {
    updateFilterUi(false);
    updateFlowRows();
  }
  updateMultiDeviceStrip();
  updateSidebarStatus();
}

async function captureToggle() {
  const btn = $("#btn-capture-toggle");
  if (btn) btn.disabled = true;
  try {
    const dev = getCurrentDevice();
    if (state.capture.capturing) {
      await apiForDevice(dev, "/capture/stop", { method: "POST", body: "{}" });
      toast("已停止抓包");
    } else {
      await apiForDevice(dev, "/capture/start", { method: "POST", body: "{}" });
      toast("抓包已启动", "success");
    }
    await loadCapture(true);
  } catch (err) {
    toast(err.message, "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}

function confirmClearFlows() {
  if (isAggregatedMode()) {
    const targets = getIncludedDevices().filter(d => d.token && getRuntime(d.deviceId).status === "online");
    if (!targets.length) return toast("当前没有在线设备可清空", "warn");
    const names = targets.map(d => `<strong>${escapeHtml(deviceDisplayName(d))}</strong>`).join("、");
    confirmModal({
      title: "清空多台设备的抓包记录",
      message: `确定要清空 ${names}（共 ${targets.length} 台设备）的全部抓包记录吗？此操作不可撤销。`,
      confirmText: "清空全部",
      danger: true,
      async onConfirm() {
        await Promise.allSettled(targets.map(dev => apiForDevice(dev, "/flows", { method: "DELETE", silentAuth: true })));
        state.flows = [];
        state.totalFlows = 0;
        state.flowsSig = "";
        state.selectedFlows.clear();
        closeInspector();
        await loadCapture(true);
        toast(`已清空 ${targets.length} 台设备的抓包记录`, "success");
      },
    });
    return;
  }

  confirmModal({
    title: "清空全部抓包记录",
    message: `确定要清空 <strong>${escapeHtml(state.deviceName)}</strong> 的全部抓包记录吗？此操作不可撤销。`,
    confirmText: "清空全部",
    danger: true,
    async onConfirm() {
      await api("/flows", { method: "DELETE" });
      state.flows = [];
      state.totalFlows = 0;
      state.flowsSig = "";
      state.selectedFlows.clear();
      closeInspector();
      await loadCapture(true);
      toast("抓包记录已清空", "success");
    },
  });
}

function confirmDeleteSelectedFlows() {
  if (!state.selectedFlows.size) return toast("请先勾选要删除的记录", "warn");
  const parsed = [...state.selectedFlows].map(parseSelectionKey);
  const byDev = new Map();
  for (const item of parsed) {
    if (!byDev.has(item.deviceId)) byDev.set(item.deviceId, []);
    byDev.get(item.deviceId).push({ id: item.id, timestamp_ms: item.timestamp_ms });
  }
  const summary = byDev.size > 1
    ? `（涉及 ${[...byDev.entries()].map(([id, rows]) => `${escapeHtml(deviceDisplayName(findDevice(id)))} ${rows.length} 条`).join("、")}）`
    : "";

  confirmModal({
    title: "删除所选记录",
    message: `确认删除已勾选的 <strong>${parsed.length}</strong> 条流量记录${summary}吗？`,
    confirmText: "删除所选",
    danger: true,
    async onConfirm() {
      await Promise.all(
        [...byDev.entries()].map(async ([devId, refs]) => {
          const dev = findDevice(devId) || getCurrentDevice();
          await apiForDevice(dev, "/flows/remove", { method: "POST", body: json(refs) });
        })
      );
      if (state.activeFlowRef && parsed.some(r => r.id === state.activeFlowRef.id && r.deviceId === state.activeFlowRef.deviceId)) {
        closeInspector();
      }
      state.selectedFlows.clear();
      await loadCapture(true);
      toast(`已删除 ${parsed.length} 条记录`, "success");
    },
  });
}

async function ensureAppCacheLoadedForDevice(dev) {
  if (!dev?.token) return;
  const rt = getRuntime(dev.deviceId);
  if (rt.appsLoaded && rt.appMap.size) return;
  try {
    const res = await apiForDevice(dev, "/apps?include_system=true", { timeoutMs: 6000, silentAuth: true });
    rt.appsLoaded = true;
    rt.appMap.clear();
    for (const app of res.apps || []) {
      if (!rt.appMap.has(app.uid) || !app.isSystem) {
        rt.appMap.set(app.uid, app);
      }
    }
    if (dev.deviceId === state.deviceId) {
      state.appMap = rt.appMap;
      state.appsLoadedForDevice = dev.deviceId;
    }
  } catch {
    // Non-fatal
  }
}

async function ensureAppCacheLoaded() {
  const targets = isAggregatedMode() ? getIncludedDevices().filter(d => d.token) : [getCurrentDevice()];
  await Promise.allSettled(targets.map(ensureAppCacheLoadedForDevice));
  if (state.mountedPage === "capture") {
    updateFilterUi(false);
    updateFlowRows();
    if (state.activeFlowDetail && state.inspectorTab === "overview") renderInspector();
  }
}

/* ==================== RULES & BREAKPOINTS PAGE ==================== */
function renderInlineDeviceSelect(selectId) {
  const devices = loadDevices();
  if (devices.length < 2) return "";
  return `
    <select class="select filter-select" id="${selectId}" title="快速切换管理的设备" style="max-width:185px">
      ${devices.map(d => `<option value="${escapeHtml(d.deviceId)}" ${d.deviceId === state.deviceId ? "selected" : ""}>${escapeHtml(deviceDisplayName(d))}</option>`).join("")}
    </select>`;
}

function mountRulesPage() {
  const main = $("#main");
  const hasOtherDevs = loadDevices().length >= 2;
  main.innerHTML = `
    <header class="topbar">
      <div class="topbar-left">
        <div class="topbar-title-group">
          <h1>规则与断点</h1>
          <span class="topbar-sub">${escapeHtml(state.deviceName)} · 重写响应、重定向与实时拦截</span>
        </div>
        ${renderInlineDeviceSelect("rules-device-select")}
      </div>
      <div class="actions">
        ${hasOtherDevs ? `<button class="btn btn-sm" id="btn-sync-rules" title="将当前页的规则同步推送到其他设备">${icon("share", "ico-sm")} 同步到其他设备</button>` : ""}
        <button class="btn btn-sm" id="btn-refresh-rules">${icon("refresh", "ico-sm")} 刷新</button>
        <button class="btn btn-sm btn-primary" id="btn-add-rule">${icon("plus", "ico-sm")} 新增规则</button>
      </div>
    </header>

    <div class="device-status-banner" id="device-status-banner"></div>

    <div class="main-scroll">
      <div class="page-toolbar">
        <div class="seg-tabs" id="rule-tabs">
          <button class="seg-tab" data-rule-tab="rewrite">重写 / Map <span class="pill" id="cnt-rewrite">0</span></button>
          <button class="seg-tab" data-rule-tab="breakpoint">断点规则 <span class="pill" id="cnt-bp">0</span></button>
          <button class="seg-tab" data-rule-tab="pending">待处理断点 <span class="pill" id="cnt-pending">0</span></button>
        </div>
        <div class="search-input-wrap" style="width:260px;background:var(--panel);border:1px solid var(--line);border-radius:8px">
          ${icon("search", "ico-sm")}
          <input class="search-input" id="rule-search" placeholder="筛选规则名称或 URL…" value="${escapeHtml(state.ruleQuery)}" />
        </div>
      </div>
      <div class="rule-list" id="rule-list-root"></div>
    </div>
  `;

  $("#rules-device-select")?.addEventListener("change", e => switchDevice(e.target.value, { forceMount: true }));
  $("#btn-sync-rules")?.addEventListener("click", () => {
    const kind = state.ruleTab === "breakpoint" ? "breakpoint" : "rewrite";
    const items = kind === "rewrite" ? state.rules : state.breakpoints;
    if (!items.length) return toast(`当前设备没有可同步的${kind === "rewrite" ? "重写规则" : "断点规则"}`, "warn");
    openSyncRulesModal(kind, items);
  });
  $("#btn-refresh-rules").onclick = () => loadRules(true);
  $("#btn-add-rule").onclick = () => openRuleEditorModal(state.ruleTab === "breakpoint" ? "breakpoint" : "rewrite");
  $("#rule-search").oninput = event => {
    state.ruleQuery = event.target.value;
    updateRulesList();
  };
  $$("#rule-tabs .seg-tab").forEach(tab => {
    tab.onclick = () => {
      state.ruleTab = tab.dataset.ruleTab;
      updateRulesList();
    };
  });

  // Delegated list interactions
  $("#rule-list-root").addEventListener("click", event => {
    const syncBtn = event.target.closest("[data-sync-rule]");
    if (syncBtn) {
      const kind = syncBtn.dataset.kind;
      const list = kind === "rewrite" ? state.rules : state.breakpoints;
      const found = list.find(r => String(r.id) === syncBtn.dataset.syncRule);
      if (found) openSyncRulesModal(kind, [found]);
      return;
    }
    const editBtn = event.target.closest("[data-edit-rule]");
    if (editBtn) {
      openRuleEditorModal(editBtn.dataset.kind, Number(editBtn.dataset.editRule));
      return;
    }
    const delBtn = event.target.closest("[data-delete-rule]");
    if (delBtn) {
      confirmDeleteRule(Number(delBtn.dataset.deleteRule), delBtn.dataset.kind);
      return;
    }
    const bpEditBtn = event.target.closest("[data-edit-pending]");
    if (bpEditBtn) {
      const item = state.pending.find(p => String(p.id) === bpEditBtn.dataset.editPending);
      if (item) openResolveBreakpointModal(item);
      return;
    }
    const bpResolveBtn = event.target.closest("[data-resolve-bp]");
    if (bpResolveBtn) {
      const item = state.pending.find(p => String(p.id) === bpResolveBtn.dataset.resolveBp);
      if (item) resolveBreakpointQuick(item, bpResolveBtn.dataset.action);
    }
  });

  $("#rule-list-root").addEventListener("change", event => {
    const toggle = event.target.closest("[data-toggle-rule]");
    if (toggle) toggleRule(Number(toggle.dataset.toggleRule), toggle.dataset.kind);
  });

  updateDeviceStatusBanner();
  updateRulesList();
}

function updateRulesList() {
  if (state.mountedPage !== "rules") return;
  const root = $("#rule-list-root");
  if (!root) return;

  $("#cnt-rewrite").textContent = String(state.rules.length);
  $("#cnt-bp").textContent = String(state.breakpoints.length);
  const cntPending = $("#cnt-pending");
  cntPending.textContent = String(state.pending.length);
  cntPending.className = `pill ${state.pending.length ? "pill-warn" : ""}`;

  $$("#rule-tabs .seg-tab").forEach(tab => tab.classList.toggle("active", tab.dataset.ruleTab === state.ruleTab));

  const q = state.ruleQuery.trim().toLowerCase();
  const filterMatch = item => !q || `${item.name || ""} ${item.url_pattern || ""} ${item.url || ""} ${item.method || ""}`.toLowerCase().includes(q);

  if (state.ruleTab === "pending") {
    const list = state.pending.filter(filterMatch);
    if (!list.length) {
      root.innerHTML = `<div class="empty">${icon("zap", "ico-lg")}<strong>当前没有待处理的断点</strong><p>配置断点规则并触发匹配请求后，拦截到的请求或响应会显示在这里。</p></div>`;
      return;
    }
    root.innerHTML = list
      .map(item => {
        const elapsed = Math.max(0, Math.floor((Date.now() - (item.created_at_ms || Date.now())) / 1000));
        const isRes = item.phase === "response";
        return `
          <article class="rule-card pending-card">
            <div class="rule-main">
              <div class="rule-title-row">
                <span class="pill ${isRes ? "pill-indigo" : "pill-warn"}">${isRes ? "响应拦截" : "请求拦截"}</span>
                <span class="method-badge ${methodClass(item.method)}">${escapeHtml(item.method || "GET")}</span>
                ${isRes ? `<span class="status-badge ${statusClass({ status: item.status })}">${item.status}</span>` : ""}
                <span class="pill tabular" data-bp-elapsed="${item.created_at_ms}">已等待 ${elapsed}s / 60s</span>
              </div>
              <div class="rule-pattern">${escapeHtml(item.url)}</div>
              <div class="muted mono" style="font-size:11.5px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">
                ${escapeHtml((item.body_text || "").slice(0, 160) || `Headers: ${(item.headers || []).length} 项 · 空消息体`)}
              </div>
            </div>
            <div class="rule-actions">
              <button class="btn btn-sm btn-primary" data-edit-pending="${item.id}">${icon("edit", "ico-sm")} 编辑并放行</button>
              <button class="btn btn-sm" data-resolve-bp="${item.id}" data-action="continue">原样放行</button>
              <button class="btn btn-sm btn-danger" data-resolve-bp="${item.id}" data-action="abort">中止</button>
            </div>
          </article>`;
      })
      .join("");
    return;
  }

  const isRewrite = state.ruleTab === "rewrite";
  const list = (isRewrite ? state.rules : state.breakpoints).filter(filterMatch);
  if (!list.length) {
    root.innerHTML = `<div class="empty">${icon("sliders", "ico-lg")}<strong>暂无${isRewrite ? "重写 / Map 规则" : "断点规则"}</strong><p>点击右上角「新增规则」创建第一条规则。</p></div>`;
    return;
  }

  root.innerHTML = list
    .map(rule => {
      const tags = [];
      if (isRewrite) {
        tags.push(`<span class="pill pill-indigo">${escapeHtml(actionTypeLabel(rule.action_type))}</span>`);
        if (rule.action_type === "map_local") tags.push(`<span class="pill">HTTP ${rule.mock_status || 200}</span>`);
        if (rule.action_type === "map_remote" && rule.map_remote_url) tags.push(`<span class="pill mono">→ ${escapeHtml(rule.map_remote_url)}</span>`);
        if (rule.delay_ms > 0) tags.push(`<span class="pill pill-warn">延迟 ${rule.delay_ms}ms</span>`);
        if ((rule.add_req_headers || []).length) tags.push(`<span class="pill">+${rule.add_req_headers.length} 请求头</span>`);
        if ((rule.add_res_headers || []).length) tags.push(`<span class="pill">+${rule.add_res_headers.length} 响应头</span>`);
        if (rule.res_body_replace_from) tags.push(`<span class="pill">响应体替换</span>`);
      } else {
        tags.push(`<span class="pill pill-warn">${escapeHtml(phaseLabel(rule.phase))}</span>`);
      }

      return `
        <article class="rule-card ${rule.enabled ? "" : "disabled"}">
          <label class="switch" title="${rule.enabled ? "已启用，点击停用" : "已停用，点击启用"}">
            <input type="checkbox" data-toggle-rule="${rule.id}" data-kind="${state.ruleTab}" ${rule.enabled ? "checked" : ""} />
            <span class="switch-track"></span>
          </label>
          <div class="rule-main">
            <div class="rule-title-row">
              <h3>${escapeHtml(rule.name)}</h3>
              <span class="method-badge ${rule.method ? methodClass(rule.method) : "method-other"}">${escapeHtml(rule.method || "ANY")}</span>
              ${tags.join("")}
            </div>
            <div class="rule-pattern">${escapeHtml(rule.url_pattern)}</div>
          </div>
          <div class="rule-actions">
            ${loadDevices().length >= 2 ? `<button class="btn btn-sm" data-sync-rule="${rule.id}" data-kind="${state.ruleTab}" title="复制推送到其他设备">${icon("share", "ico-sm")} 同步</button>` : ""}
            <button class="btn btn-sm" data-edit-rule="${rule.id}" data-kind="${state.ruleTab}">${icon("edit", "ico-sm")} 编辑</button>
            <button class="btn btn-sm btn-danger" data-delete-rule="${rule.id}" data-kind="${state.ruleTab}">${icon("trash", "ico-sm")}</button>
          </div>
        </article>`;
    })
    .join("");
}

function openSyncRulesModal(kind, rulesToPush) {
  const others = loadDevices().filter(d => d.deviceId !== state.deviceId);
  if (!others.length) return toast("暂无其他可同步的设备", "warn");
  const isRewrite = kind === "rewrite";
  openModal({
    title: `同步${isRewrite ? "重写规则" : "断点规则"}到其他设备`,
    body: `
      <p class="muted" style="margin:0">将 <strong>${rulesToPush.length}</strong> 条${isRewrite ? "重写 / Map 规则" : "断点规则"}推送到勾选的目标设备（以新增规则方式下发，不覆盖目标设备原有规则）。</p>
      <div class="sync-device-list" id="sync-target-list">
        ${others.map(d => {
          const rt = getRuntime(d.deviceId);
          const ready = Boolean(d.token) && rt.status !== "unauthorized";
          return `
            <label class="sync-device-row">
              <input type="checkbox" data-sync-dev="${escapeHtml(d.deviceId)}" ${ready ? "checked" : "disabled"} />
              <span class="device-color-dot" style="background:${escapeHtml(d.color || DEVICE_COLORS[0])}"></span>
              <span style="flex:1;min-width:0">
                <strong style="display:block;font-size:13px">${escapeHtml(deviceDisplayName(d))}</strong>
                <small class="muted mono" style="font-size:11px">${escapeHtml(d.address)}</small>
              </span>
              <span class="pill ${rt.status === "online" ? "pill-good" : "pill-warn"}">${rt.status === "online" ? "在线" : !d.token || rt.status === "unauthorized" ? "需配对" : "离线"}</span>
            </label>`;
        }).join("")}
      </div>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="button" id="sync-rules-confirm">${icon("share", "ico-sm")} 开始同步</button>
    `,
    onMount(modal) {
      $("#sync-rules-confirm", modal).onclick = async () => {
        const devIds = $$("[data-sync-dev]:checked", modal).map(el => el.dataset.syncDev);
        if (!devIds.length) return toast("请至少勾选一台目标设备", "warn");
        const btn = $("#sync-rules-confirm", modal);
        btn.disabled = true;
        const endpoint = isRewrite ? "/rules/rewrite" : "/breakpoints/rules";
        let okDevices = 0;
        let failDevices = 0;
        await Promise.all(
          devIds.map(async devId => {
            const dev = findDevice(devId);
            if (!dev?.token) { failDevices++; return; }
            try {
              for (const rule of rulesToPush) {
                const payload = { ...rule };
                delete payload.id;
                await apiForDevice(dev, endpoint, { method: "POST", body: json(payload), silentAuth: true });
              }
              okDevices++;
            } catch {
              failDevices++;
            }
          })
        );
        closeModal();
        if (okDevices) toast(`已同步 ${rulesToPush.length} 条规则至 ${okDevices} 台设备${failDevices ? `（${failDevices} 台失败）` : ""}`, "success");
        else toast("同步失败，请检查目标设备连接状态", "error");
      };
    },
  });
}

function openRuleEditorModal(kind = "rewrite", id = null, preset = null, targetDeviceId = state.deviceId) {
  const targetDev = findDevice(targetDeviceId) || getCurrentDevice();
  const existing = id ? (kind === "rewrite" ? state.rules : state.breakpoints).find(r => r.id === id) : null;
  const r = existing || preset || {};
  const isRewrite = kind === "rewrite";
  const showTargetHint = loadDevices().length >= 2;

  openModal({
    title: `${existing ? "编辑" : "新增"}${isRewrite ? "重写 / Map 规则" : "断点规则"}${showTargetHint ? ` · ${deviceDisplayName(targetDev)}` : ""}`,
    size: isRewrite ? "modal-lg" : "",
    body: `
      <form id="rule-modal-form" class="form-grid">
        <label class="field-group">
          <span class="field-label">规则名称</span>
          <input class="field" name="name" required value="${escapeHtml(r.name || "")}" placeholder="例如：Mock 首页配置" />
        </label>
        <label class="field-group">
          <span class="field-label">HTTP 方法 <span class="field-hint">留空匹配所有方法</span></span>
          <input class="field mono" name="method" list="http-methods-datalist" value="${escapeHtml(r.method || "")}" placeholder="任意方法" />
          <datalist id="http-methods-datalist">
            <option value="GET"></option><option value="POST"></option><option value="PUT"></option>
            <option value="PATCH"></option><option value="DELETE"></option>
          </datalist>
        </label>
        <label class="field-group wide">
          <span class="field-label">URL 匹配模式 <span class="field-hint">支持子串或通配符 *（例如 *api.example.com/v1/*）</span></span>
          <input class="field mono" name="url_pattern" required value="${escapeHtml(r.url_pattern || "")}" placeholder="*example.com/api/*" />
        </label>

        ${isRewrite ? `
          <label class="field-group">
            <span class="field-label">执行动作</span>
            <select class="select" name="action_type" id="rule-action-type">
              <option value="rewrite_headers">修改请求 / 响应头及内容</option>
              <option value="map_local">Map Local（直接返回 Mock 响应）</option>
              <option value="map_remote">Map Remote（转发至其他服务器）</option>
            </select>
          </label>
          <label class="field-group">
            <span class="field-label">模拟延迟 (ms)</span>
            <input class="field mono" name="delay_ms" type="number" min="0" max="60000" value="${Number(r.delay_ms || 0)}" />
          </label>

          <div id="sec-map-remote" class="form-grid wide" style="display:none">
            <label class="field-group wide">
              <span class="field-label">Map Remote 目标地址</span>
              <input class="field mono" name="map_remote_url" value="${escapeHtml(r.map_remote_url || "")}" placeholder="https://staging.example.com:8443" />
            </label>
          </div>

          <div id="sec-map-local" class="form-grid wide" style="display:none">
            <label class="field-group">
              <span class="field-label">Mock 状态码</span>
              <input class="field mono" name="mock_status" type="number" value="${Number(r.mock_status || 200)}" />
            </label>
            <label class="field-group">
              <span class="field-label">Content-Type</span>
              <input class="field mono" name="mock_content_type" list="ct-datalist" value="${escapeHtml(r.mock_content_type || "application/json")}" />
              <datalist id="ct-datalist">
                <option value="application/json"></option>
                <option value="text/plain; charset=utf-8"></option>
                <option value="text/html; charset=utf-8"></option>
              </datalist>
            </label>
            <label class="field-group wide">
              <span class="field-label">
                <span>Mock 响应体</span>
                <button class="btn btn-xs btn-ghost" type="button" id="rule-fmt-json">${icon("code", "ico-sm")} 格式化 JSON</button>
              </span>
              <textarea class="area mono" name="mock_body" rows="6" placeholder='{"code": 0, "data": {}}'>${escapeHtml(r.mock_body || "")}</textarea>
            </label>
          </div>

          <div id="sec-rewrite-headers" class="form-grid wide">
            <label class="field-group">
              <span class="field-label">添加 / 覆盖请求头 <span class="field-hint">每行 Name: Value</span></span>
              <textarea class="area mono" name="add_req_headers" rows="3" placeholder="X-Debug: 1">${escapeHtml(headersToText(r.add_req_headers || []))}</textarea>
            </label>
            <label class="field-group">
              <span class="field-label">添加 / 覆盖响应头 <span class="field-hint">每行 Name: Value</span></span>
              <textarea class="area mono" name="add_res_headers" rows="3" placeholder="Access-Control-Allow-Origin: *">${escapeHtml(headersToText(r.add_res_headers || []))}</textarea>
            </label>
            <label class="field-group">
              <span class="field-label">删除请求头 <span class="field-hint">逗号分隔</span></span>
              <input class="field mono" name="remove_req_headers" value="${escapeHtml((r.remove_req_headers || []).join(", "))}" placeholder="If-None-Match, Accept-Encoding" />
            </label>
            <label class="field-group">
              <span class="field-label">删除响应头 <span class="field-hint">逗号分隔</span></span>
              <input class="field mono" name="remove_res_headers" value="${escapeHtml((r.remove_res_headers || []).join(", "))}" placeholder="Content-Security-Policy" />
            </label>
            <label class="field-group">
              <span class="field-label">响应体查找文本</span>
              <input class="field mono" name="res_body_replace_from" value="${escapeHtml(r.res_body_replace_from || "")}" placeholder="要替换的原文" />
            </label>
            <label class="field-group">
              <span class="field-label">替换为</span>
              <input class="field mono" name="res_body_replace_to" value="${escapeHtml(r.res_body_replace_to || "")}" placeholder="替换后的内容" />
            </label>
          </div>
        ` : `
          <label class="field-group wide">
            <span class="field-label">拦截阶段</span>
            <select class="select" name="phase" id="rule-phase">
              <option value="request">仅拦截请求（发出前修改）</option>
              <option value="response">仅拦截响应（返回给 App 前修改）</option>
              <option value="both">同时拦截请求与响应</option>
            </select>
          </label>
        `}

        <div class="wide" style="display:flex;align-items:center;justify-content:space-between;padding:10px 12px;border:1px solid var(--line);border-radius:9px;background:var(--bg-subtle)">
          <span style="font-weight:600">立即启用此规则</span>
          <label class="switch">
            <input type="checkbox" name="enabled" ${r.enabled !== false ? "checked" : ""} />
            <span class="switch-track"></span>
          </label>
        </div>
      </form>
    `,
    footer: `
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="rule-modal-form" id="rule-save-btn">保存规则</button>
    `,
    onMount(modal) {
      if (isRewrite) {
        const actionSel = $("#rule-action-type", modal);
        actionSel.value = r.action_type || "rewrite_headers";
        const syncSections = () => {
          const val = actionSel.value;
          $("#sec-map-local", modal).style.display = val === "map_local" ? "grid" : "none";
          $("#sec-map-remote", modal).style.display = val === "map_remote" ? "grid" : "none";
          $("#sec-rewrite-headers", modal).style.display = val === "map_local" ? "none" : "grid";
        };
        actionSel.onchange = syncSections;
        syncSections();

        $("#rule-fmt-json", modal).onclick = () => {
          const ta = $("[name=mock_body]", modal);
          try {
            ta.value = JSON.stringify(JSON.parse(ta.value), null, 2);
            toast("JSON 已格式化", "success");
          } catch {
            toast("Mock 响应体不是有效 JSON", "warn");
          }
        };
      } else {
        $("#rule-phase", modal).value = r.phase || "request";
      }

      $("#rule-modal-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#rule-save-btn", modal);
        btn.disabled = true;
        try {
          const enabled = form.elements.namedItem("enabled").checked;
          if (isRewrite) {
            const payload = {
              name: String(data.get("name") || "").trim(),
              enabled,
              url_pattern: String(data.get("url_pattern") || "").trim(),
              method: String(data.get("method") || "").trim().toUpperCase(),
              action_type: data.get("action_type"),
              map_remote_url: String(data.get("map_remote_url") || "").trim(),
              mock_status: Number(data.get("mock_status") || 200),
              mock_content_type: String(data.get("mock_content_type") || "application/json").trim(),
              mock_body: String(data.get("mock_body") || ""),
              add_req_headers: parseHeaderLines(data.get("add_req_headers")),
              add_res_headers: parseHeaderLines(data.get("add_res_headers")),
              remove_req_headers: String(data.get("remove_req_headers") || "").split(",").map(x => x.trim()).filter(Boolean),
              remove_res_headers: String(data.get("remove_res_headers") || "").split(",").map(x => x.trim()).filter(Boolean),
              res_body_replace_from: String(data.get("res_body_replace_from") || ""),
              res_body_replace_to: String(data.get("res_body_replace_to") || ""),
              delay_ms: Number(data.get("delay_ms") || 0),
            };
            if (existing?.id) payload.id = existing.id;
            await apiForDevice(targetDev, "/rules/rewrite", { method: "POST", body: json(payload) });
          } else {
            const payload = {
              name: String(data.get("name") || "").trim(),
              enabled,
              url_pattern: String(data.get("url_pattern") || "").trim(),
              method: String(data.get("method") || "").trim().toUpperCase(),
              phase: data.get("phase"),
            };
            if (existing?.id) payload.id = existing.id;
            await apiForDevice(targetDev, "/breakpoints/rules", { method: "POST", body: json(payload) });
          }
          closeModal();
          toast(`规则已保存到 ${deviceDisplayName(targetDev)}`, "success");
          if (targetDev.deviceId === state.deviceId) await loadRules(true);
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

function openResolveBreakpointModal(item) {
  const isRes = item.phase === "response";
  openModal({
    title: `编辑并放行${isRes ? "响应" : "请求"}断点`,
    size: "modal-lg",
    body: `
      <div class="inspector-url">${escapeHtml(item.method)} ${escapeHtml(item.url)}</div>
      <form id="bp-resolve-form" class="form-grid">
        ${isRes ? `
          <label class="field-group wide">
            <span class="field-label">响应状态码</span>
            <input class="field mono" name="status" type="number" value="${Number(item.status || 200)}" />
          </label>
        ` : ""}
        <label class="field-group wide">
          <span class="field-label">${isRes ? "响应头" : "请求头"} <span class="field-hint">每行 Name: Value</span></span>
          <textarea class="area mono" name="headers" rows="6">${escapeHtml(headersToText(item.headers || []))}</textarea>
        </label>
        <label class="field-group wide">
          <span class="field-label">
            <span>${isRes ? "响应体" : "请求体"}</span>
            <button class="btn btn-xs btn-ghost" type="button" id="bp-fmt-json">${icon("code", "ico-sm")} 格式化 JSON</button>
          </span>
          <textarea class="area mono" name="body_text" rows="8">${escapeHtml(item.body_text || "")}</textarea>
        </label>
      </form>
    `,
    footer: `
      <button class="btn btn-danger" type="button" id="bp-abort-btn" style="margin-right:auto">中止请求</button>
      <button class="btn" type="button" data-close>取消</button>
      <button class="btn btn-primary" type="submit" form="bp-resolve-form" id="bp-continue-btn">${icon("check", "ico-sm")} 应用修改并放行</button>
    `,
    onMount(modal) {
      $("#bp-fmt-json", modal).onclick = () => {
        const ta = $("[name=body_text]", modal);
        try {
          ta.value = JSON.stringify(JSON.parse(ta.value), null, 2);
          toast("JSON 已格式化", "success");
        } catch {
          toast("当前内容不是有效的 JSON", "warn");
        }
      };

      $("#bp-abort-btn", modal).onclick = async () => {
        await resolveBreakpointQuick(item, "abort");
        closeModal();
      };

      $("#bp-resolve-form", modal).onsubmit = async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const data = new FormData(form);
        const btn = $("#bp-continue-btn", modal);
        btn.disabled = true;
        try {
          await api(`/breakpoints/pending/${item.id}/resolve`, {
            method: "POST",
            body: json({
              action: "continue",
              status: isRes ? Number(data.get("status") || item.status || 200) : 200,
              headers: parseHeaderLines(data.get("headers")),
              body_text: String(data.get("body_text") || ""),
            }),
          });
          closeModal();
          toast("已应用修改并放行", "success");
          await loadRules(true);
        } catch (err) {
          toast(err.message, "error");
          btn.disabled = false;
        }
      };
    },
  });
}

async function resolveBreakpointQuick(item, action) {
  try {
    await api(`/breakpoints/pending/${item.id}/resolve`, {
      method: "POST",
      body: json({
        action,
        status: item.status || 200,
        headers: item.headers || [],
        body_text: item.body_text || "",
      }),
    });
    toast(action === "abort" ? "请求已中止" : "已原样放行", "success");
    await loadRules(true);
  } catch (err) {
    toast(err.message, "error");
  }
}

async function toggleRule(id, kind) {
  try {
    await api(`/${kind === "rewrite" ? "rules/rewrite" : "breakpoints/rules"}/${id}/toggle`, { method: "POST", body: "{}" });
    await loadRules(false);
  } catch (err) {
    toast(err.message, "error");
    await loadRules(false);
  }
}

function confirmDeleteRule(id, kind) {
  confirmModal({
    title: "删除规则",
    message: "确定要删除这条规则吗？删除后将立即停止匹配。",
    confirmText: "删除",
    danger: true,
    async onConfirm() {
      await api(`/${kind === "rewrite" ? "rules/rewrite" : "breakpoints/rules"}/${id}`, { method: "DELETE" });
      toast("规则已删除", "success");
      await loadRules(true);
    },
  });
}

async function loadRules(showErr = false) {
  const gen = state.viewGeneration;
  const dev = getCurrentDevice();
  if (!dev?.token) return;
  try {
    const [rewrite, breakpoint, pending] = await Promise.all([
      apiForDevice(dev, "/rules/rewrite"),
      apiForDevice(dev, "/breakpoints/rules"),
      apiForDevice(dev, "/breakpoints/pending"),
    ]);
    if (gen !== state.viewGeneration || dev.deviceId !== state.deviceId) return;
    state.rules = rewrite.rules || [];
    state.breakpoints = breakpoint.rules || [];
    state.pending = pending.pending || [];
    state.capture.pendingBreakpoints = state.pending.length;
    const rt = getRuntime(dev.deviceId);
    rt.capture = { ...rt.capture, pendingBreakpoints: state.pending.length };
    rt.rulesCount = state.rules.length + state.breakpoints.length;
    updateRulesList();
    updateSidebarStatus();
    renderSidebarDevices();
  } catch (err) {
    if (showErr && gen === state.viewGeneration) toast(err.message, "error");
  }
}

/* ==================== APPS PAGE ==================== */
function hasUnsavedApps() {
  if (state.appModeDraft !== state.savedAppMode) return true;
  if (state.selectedAppUids.size !== state.savedAppUids.size) return true;
  for (const uid of state.selectedAppUids) {
    if (!state.savedAppUids.has(uid)) return true;
  }
  return false;
}

function mountAppsPage() {
  disconnectAppIconObserver();
  const main = $("#main");
  main.innerHTML = `
    <header class="topbar">
      <div class="topbar-left">
        <div class="topbar-title-group">
          <h1>应用管理</h1>
          <span class="topbar-sub">${escapeHtml(state.deviceName)} · 选择需要捕获或排除的 Android 应用</span>
        </div>
        ${renderInlineDeviceSelect("apps-device-select")}
        <span class="dirty-pill" id="apps-dirty-pill" style="display:none">有未保存更改</span>
      </div>
      <div class="actions">
        <button class="btn btn-sm" id="btn-reload-apps">${icon("refresh", "ico-sm")} 重新读取</button>
        <button class="btn btn-sm btn-primary" id="btn-save-apps">${icon("check", "ico-sm")} 保存并应用</button>
      </div>
    </header>

    <div class="device-status-banner" id="device-status-banner"></div>

    <div class="main-scroll">
      <div class="mode-cards" id="app-mode-cards">
        <button class="mode-card" data-app-mode="whitelist">
          <strong>${icon("shield", "ico-sm")} 白名单模式</strong>
          <small>仅抓包下方勾选的应用，流量最干净、性能损耗最低（推荐）。</small>
        </button>
        <button class="mode-card" data-app-mode="blacklist">
          <strong>${icon("alert", "ico-sm")} 黑名单模式</strong>
          <small>排除下方勾选的应用，抓包手机上其余所有应用的网络请求。</small>
        </button>
        <button class="mode-card" data-app-mode="all">
          <strong>${icon("grid", "ico-sm")} 全局模式</strong>
          <small>捕获设备上全部应用的流量，忽略勾选列表。</small>
        </button>
      </div>

      <section class="card">
        <div class="page-toolbar" style="margin-bottom:14px">
          <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
            <div class="search-input-wrap" style="width:260px;background:var(--bg-subtle);border:1px solid var(--line);border-radius:8px">
              ${icon("search", "ico-sm")}
              <input class="search-input" id="app-search" placeholder="搜索应用名、包名或 UID…" value="${escapeHtml(state.appQuery)}" />
            </div>
            <div class="chip-group" id="app-filter-chips">
              <button class="chip-btn" data-app-tab="all">全部</button>
              <button class="chip-btn" data-app-tab="selected">已选 (<span id="apps-sel-cnt">0</span>)</button>
              <button class="chip-btn" data-app-tab="user">仅用户应用</button>
            </div>
          </div>

          <div class="actions">
            <label class="switch" style="font-size:12.5px;color:var(--text-2)">
              <input type="checkbox" id="show-system-apps" ${state.showSystem ? "checked" : ""} />
              <span class="switch-track"></span>
              <span>包含系统应用</span>
            </label>
            <button class="btn btn-sm" id="btn-clear-app-sel">清空选择</button>
          </div>
        </div>

        <div class="app-grid" id="app-grid-root">
          <div class="empty" style="grid-column:1/-1"><p>正在读取手机已安装应用…</p></div>
        </div>
      </section>
    </div>
  `;

  $("#apps-device-select")?.addEventListener("change", e => switchDevice(e.target.value, { forceMount: true }));
  $$("#app-mode-cards .mode-card").forEach(card => {
    card.onclick = () => {
      state.appModeDraft = card.dataset.appMode;
      updateAppsUi();
    };
  });
  $("#app-search").oninput = event => {
    state.appQuery = event.target.value;
    updateAppsUi();
  };
  $$("#app-filter-chips .chip-btn").forEach(btn => {
    btn.onclick = () => {
      state.appFilterTab = btn.dataset.appTab;
      updateAppsUi();
    };
  });
  $("#show-system-apps").onchange = event => {
    state.showSystem = event.target.checked;
    loadApps({ resetDraft: false });
  };
  $("#btn-clear-app-sel").onclick = () => {
    state.selectedAppUids.clear();
    updateAppsUi();
  };
  $("#btn-reload-apps").onclick = () => loadApps({ resetDraft: true });
  $("#btn-save-apps").onclick = saveApps;

  $("#app-grid-root").addEventListener("change", event => {
    const input = event.target.closest("[data-app-uid]");
    if (!input) return;
    const uid = Number(input.dataset.appUid);
    if (input.checked) state.selectedAppUids.add(uid);
    else state.selectedAppUids.delete(uid);
    updateAppsUi();
  });

  updateDeviceStatusBanner();
  updateAppsUi();
}

async function loadApps({ resetDraft = false } = {}) {
  const gen = state.viewGeneration;
  const dev = getCurrentDevice();
  if (!dev?.token) {
    updateDeviceStatusBanner();
    return;
  }
  try {
    if (resetDraft || !state.apps.length) {
      const cap = await apiForDevice(dev, "/capture").catch(() => state.capture);
      if (gen !== state.viewGeneration) return;
      state.capture = cap;
      getRuntime(dev.deviceId).capture = cap;
      state.savedAppMode = cap.mode || "whitelist";
      state.savedAppUids = new Set(cap.targetUids || []);
      if (resetDraft || !hasUnsavedApps()) {
        state.appModeDraft = state.savedAppMode;
        state.selectedAppUids = new Set(state.savedAppUids);
      }
    }
    const result = await apiForDevice(dev, `/apps?include_system=${state.showSystem}`);
    if (gen !== state.viewGeneration) return;
    state.apps = result.apps || [];
    const rt = getRuntime(dev.deviceId);
    for (const app of state.apps) {
      if (!rt.appMap.has(app.uid) || !app.isSystem) rt.appMap.set(app.uid, app);
    }
    state.appMap = rt.appMap;
    updateAppsUi();
    updateSidebarStatus();
  } catch (err) {
    if (gen === state.viewGeneration) toast(err.message, "error");
  }
}

function updateAppsUi() {
  if (state.mountedPage !== "apps") return;
  $("#apps-device-select")?.addEventListener("change", e => switchDevice(e.target.value, { forceMount: true }));
  $$("#app-mode-cards .mode-card").forEach(card => {
    card.classList.toggle("active", card.dataset.appMode === state.appModeDraft);
  });
  $$("#app-filter-chips .chip-btn").forEach(btn => {
    btn.classList.toggle("active", btn.dataset.appTab === state.appFilterTab);
  });
  const selCnt = $("#apps-sel-cnt");
  if (selCnt) selCnt.textContent = String(state.selectedAppUids.size);

  const dirty = hasUnsavedApps();
  const dirtyPill = $("#apps-dirty-pill");
  if (dirtyPill) dirtyPill.style.display = dirty ? "inline-flex" : "none";

  const root = $("#app-grid-root");
  if (!root) return;
  const q = state.appQuery.trim().toLowerCase();
  const filtered = state.apps
    .filter(app => {
      if (state.appFilterTab === "selected" && !state.selectedAppUids.has(app.uid)) return false;
      if (state.appFilterTab === "user" && app.isSystem) return false;
      if (!q) return true;
      return `${app.appName} ${app.packageName} ${app.uid}`.toLowerCase().includes(q);
    })
    .sort((a, b) => {
      const aSel = state.selectedAppUids.has(a.uid) ? 0 : 1;
      const bSel = state.selectedAppUids.has(b.uid) ? 0 : 1;
      if (aSel !== bSel) return aSel - bSel;
      return (a.appName || "").localeCompare(b.appName || "", "zh-CN");
    });

  if (!filtered.length) {
    root.innerHTML = `<div class="empty" style="grid-column:1/-1">${icon("grid", "ico-lg")}<strong>没有匹配的应用</strong><p>尝试修改搜索词或切换上方筛选条件。</p></div>`;
    return;
  }

  const devId = state.deviceId;
  root.innerHTML = filtered
    .map(app => {
      const checked = state.selectedAppUids.has(app.uid);
      const initial = (app.appName || app.packageName || "?").trim().slice(0, 1).toUpperCase();
      const iconKey = app.packageName ? `${devId}::${app.packageName}` : "";
      const cachedUrl = iconKey ? state.appIconUrls.get(iconKey) : null;
      const hasImg = cachedUrl && cachedUrl !== "miss";
      return `
        <label class="app-card ${checked ? "selected" : ""}">
          <input type="checkbox" data-app-uid="${app.uid}" ${checked ? "checked" : ""} />
          <span class="app-avatar ${hasImg ? "has-icon" : ""}" style="background:${avatarColor(app.packageName || app.appName)}" data-app-icon-pkg="${escapeHtml(app.packageName || "")}" data-app-icon-dev="${escapeHtml(devId)}">
            <span>${escapeHtml(initial)}</span>
            ${hasImg ? `<img src="${cachedUrl}" alt="" />` : ""}
          </span>
          <span class="app-info">
            <strong title="${escapeHtml(app.appName)}">${escapeHtml(app.appName)}</strong>
            <small title="${escapeHtml(app.packageName)}">${escapeHtml(app.packageName)} · ${app.uid}</small>
          </span>
          <span class="pill ${app.isSystem ? "" : "pill-accent"}">${app.isSystem ? "系统" : "用户"}</span>
        </label>`;
    })
    .join("");

  observeAppIcons(root);
}

const appIconQueue = [];
let appIconActive = 0;

function disconnectAppIconObserver() {
  if (state.appIconObserver) {
    state.appIconObserver.disconnect();
    state.appIconObserver = null;
  }
  appIconQueue.length = 0;
}

function observeAppIcons(root) {
  disconnectAppIconObserver();
  const nodes = $$("[data-app-icon-pkg]", root).filter(el => {
    const pkg = el.dataset.appIconPkg;
    const devId = el.dataset.appIconDev;
    if (!pkg || !devId) return false;
    const key = `${devId}::${pkg}`;
    return !state.appIconUrls.has(key);
  });
  if (!nodes.length) return;

  if (typeof IntersectionObserver !== "function") {
    nodes.forEach(el => enqueueAppIcon(el.dataset.appIconDev, el.dataset.appIconPkg));
    return;
  }

  const scrollRoot = $(".main-scroll") || null;
  const observer = new IntersectionObserver(
    entries => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        const el = entry.target;
        observer.unobserve(el);
        enqueueAppIcon(el.dataset.appIconDev, el.dataset.appIconPkg);
      }
    },
    { root: scrollRoot, rootMargin: "220px 0px" }
  );
  state.appIconObserver = observer;
  nodes.forEach(el => observer.observe(el));
}

function enqueueAppIcon(devId, pkg) {
  if (!devId || !pkg) return;
  const key = `${devId}::${pkg}`;
  if (state.appIconUrls.has(key) || state.appIconInFlight.has(key)) return;
  state.appIconInFlight.add(key);
  appIconQueue.push({ devId, pkg, key });
  pumpAppIconQueue();
}

function pumpAppIconQueue() {
  const MAX_CONCURRENCY = 6;
  while (appIconActive < MAX_CONCURRENCY && appIconQueue.length > 0) {
    const job = appIconQueue.shift();
    appIconActive++;
    fetchAppIcon(job).finally(() => {
      appIconActive--;
      pumpAppIconQueue();
    });
  }
}

async function fetchAppIcon({ devId, pkg, key }) {
  const dev = findDevice(devId) || getCurrentDevice();
  if (!dev?.token) {
    state.appIconInFlight.delete(key);
    return;
  }
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 6000);
  try {
    const url = `${dev.address}${API}/apps/icon?package=${encodeURIComponent(pkg)}`;
    const res = await fetch(url, {
      headers: { Authorization: `Bearer ${dev.token}` },
      signal: controller.signal,
    });
    if (!res.ok) {
      if (res.status === 404 || res.status === 400) state.appIconUrls.set(key, "miss");
      return;
    }
    const blob = await res.blob();
    if (!blob.size) {
      state.appIconUrls.set(key, "miss");
      return;
    }
    const objectUrl = URL.createObjectURL(blob);
    state.appIconUrls.set(key, objectUrl);
    applyAppIconToDom(devId, pkg, objectUrl);
  } catch {
    // Keep uncached on transient network errors so reopening/re-scrolling can retry.
  } finally {
    clearTimeout(timer);
    state.appIconInFlight.delete(key);
  }
}

function applyAppIconToDom(devId, pkg, objectUrl) {
  const root = $("#app-grid-root");
  if (!root) return;
  $$("[data-app-icon-pkg]", root).forEach(el => {
    if (el.dataset.appIconDev !== devId || el.dataset.appIconPkg !== pkg) return;
    el.classList.add("has-icon");
    let img = el.querySelector("img");
    if (!img) {
      img = document.createElement("img");
      img.alt = "";
      el.appendChild(img);
    }
    img.src = objectUrl;
  });
}

async function saveApps() {
  const btn = $("#btn-save-apps");
  if (btn) btn.disabled = true;
  try {
    const config = await api("/apps/selection", {
      method: "PUT",
      body: json({
        mode: state.appModeDraft,
        targetUids: [...state.selectedAppUids],
        showSystemApps: state.showSystem,
      }),
    });
    state.capture = config;
    getRuntime(state.deviceId).capture = config;
    state.savedAppMode = config.mode || state.appModeDraft;
    state.savedAppUids = new Set(config.targetUids || []);
    state.appModeDraft = state.savedAppMode;
    state.selectedAppUids = new Set(state.savedAppUids);
    updateAppsUi();
    updateSidebarStatus();
    renderSidebarDevices();
    toast(config.capturing ? "应用配置已保存并热更新至抓包引擎" : "应用配置已保存", "success");
  } catch (err) {
    toast(err.message, "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}

/* ==================== NAVIGATION, POLLING & SHORTCUTS ==================== */
async function loadPage(initial = false) {
  if (!state.token && !isAggregatedMode()) return;
  if (state.page === "capture") {
    await Promise.all([loadCapture(initial), ensureAppCacheLoaded(), loadFilterPresets()]);
  } else if (state.page === "rules") {
    await loadRules(initial);
  } else if (state.page === "apps") {
    await loadApps({ resetDraft: initial });
  }
}

function startPolling() {
  stopPolling();
  state.pollTimer = setInterval(async () => {
    const hasAnyToken = Boolean(state.token) || loadDevices().some(d => d.token);
    if (!hasAnyToken || state.pollingPaused || document.hidden || state.pollingInFlight) return;
    state.pollingInFlight = true;
    try {
      state.multiHealthCounter = (state.multiHealthCounter + 1) % 3;
      if (state.page === "capture") {
        if (isAggregatedMode()) {
          await loadFlows(false);
          if (state.multiHealthCounter === 0) await pollAllDevicesStatus();
        } else {
          await loadCapture(false);
          await loadFlows(false);
          if (state.multiHealthCounter === 0 && loadDevices().length >= 2) await pollAllDevicesStatus();
        }
      } else if (state.page === "rules") {
        await loadRules(false);
        if (state.multiHealthCounter === 0 && loadDevices().length >= 2) await pollAllDevicesStatus();
      } else if (state.multiHealthCounter === 0 && loadDevices().length >= 2) {
        await pollAllDevicesStatus();
      }
    } finally {
      state.pollingInFlight = false;
    }
  }, 1500);

  // Update pending breakpoint elapsed timers smoothly every second
  state.tickTimer = setInterval(() => {
    if (state.mountedPage !== "rules" || state.ruleTab !== "pending") return;
    $$("[data-bp-elapsed]").forEach(el => {
      const created = Number(el.dataset.bpElapsed || 0);
      const sec = Math.max(0, Math.floor((Date.now() - created) / 1000));
      el.textContent = `已等待 ${sec}s / 60s`;
    });
  }, 1000);
}

function stopPolling() {
  clearInterval(state.pollTimer);
  clearInterval(state.tickTimer);
  state.pollTimer = null;
  state.tickTimer = null;
}

let shortcutsBound = false;

function bindGlobalShortcuts() {
  if (shortcutsBound) return;
  shortcutsBound = true;
  document.addEventListener("click", event => {
    if (!event.target.closest(".ctx-menu")) closeContextMenu();
  });
  window.addEventListener("keydown", event => {
    if (event.key === "Escape") {
      if ($(".ctx-menu")) {
        closeContextMenu();
      } else if ($(".modal-backdrop")) {
        closeModal();
      } else if (state.activeFlowRef && state.page === "capture") {
        closeInspector();
      }
      return;
    }

    const tag = (document.activeElement?.tagName || "").toLowerCase();
    const typing = tag === "input" || tag === "textarea" || tag === "select";
    if (typing || $(".modal-backdrop")) return;

    if (event.key === "/") {
      const target = state.page === "capture" ? $("#flow-query") : state.page === "rules" ? $("#rule-search") : $("#app-search");
      if (target) {
        event.preventDefault();
        target.focus();
      }
      return;
    }

    if (state.page === "capture" && (event.key === "ArrowDown" || event.key === "ArrowUp")) {
      const list = getSortedFlows();
      if (!list.length) return;
      event.preventDefault();
      const idx = state.activeFlowRef
        ? list.findIndex(f => f.id === state.activeFlowRef.id && (f._deviceId || state.deviceId) === state.activeFlowRef.deviceId)
        : -1;
      const nextIdx = event.key === "ArrowDown"
        ? (idx < 0 ? 0 : Math.min(list.length - 1, idx + 1))
        : (idx <= 0 ? 0 : idx - 1);
      const nextFlow = list[nextIdx];
      if (nextFlow) {
        const devId = nextFlow._deviceId || state.deviceId;
        selectFlow(nextFlow.id, devId);
        $(`tr[data-flow-id="${nextFlow.id}"][data-device-id="${CSS.escape(devId)}"]`)?.scrollIntoView({ block: "nearest" });
      }
    }
  });
}

/* ==================== BOOT ==================== */
async function boot(keepBaseUrl = false) {
  bindGlobalShortcuts();

  // If sessionStorage is empty (e.g. reopened tab), seamlessly try matching saved device in localStorage
  if (!state.token && !keepBaseUrl) {
    const saved = loadDevices();
    const byOrigin = saved.find(d => d.token && normalizeDeviceAddress(d.address) === normalizeDeviceAddress(location.origin));
    const fallback = byOrigin || saved.find(d => d.token);
    if (fallback) {
      state.deviceId = fallback.deviceId;
      state.deviceName = deviceDisplayName(fallback);
      state.address = fallback.address;
      state.baseUrl = fallback.address;
      state.token = fallback.token;
      persistSession();
    }
  }

  if (state.token) {
    try {
      const device = await probeDeviceInfo(state.baseUrl, state.token, 3500);
      if (!device.paired) throw new Error("连接已失效");
      applyConnectedDevice({
        token: state.token,
        deviceId: device.deviceId,
        deviceName: device.deviceName,
        appVersion: device.appVersion || "",
        baseUrl: state.baseUrl,
      });
      if (state.viewMode === "all" && loadDevices().length < 2) {
        state.viewMode = "single";
        persistSession();
      }
      mountShell();
      await loadPage(true);
      loadRules(false);
      pollAllDevicesStatus();
      startPolling();
      return;
    } catch {
      const failedId = state.deviceId;
      if (failedId) updateDeviceRecord(failedId, { token: "" });
      state.token = "";
      sessionStorage.removeItem("skynet_token");
      if (keepBaseUrl) {
        renderPairing("该设备之前的会话令牌已失效，请重新输入 6 位配对码。");
        return;
      }
    }
  }
  if (!keepBaseUrl) state.baseUrl = location.origin;
  renderPairing();
}

boot();

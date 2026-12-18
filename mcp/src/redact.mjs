export const REDACTED = "[REDACTED]";

const SENSITIVE_HEADERS = new Set([
  "authorization",
  "proxy-authorization",
  "cookie",
  "set-cookie",
  "x-api-key",
  "x-auth-token",
  "x-access-token",
  "x-csrf-token",
  "x-xsrf-token",
  "x-session-token"
]);

const SENSITIVE_QUERY_KEYS = new Set([
  "token",
  "access_token",
  "refresh_token",
  "id_token",
  "api_key",
  "apikey",
  "key",
  "secret",
  "password",
  "passwd",
  "pwd",
  "auth",
  "session",
  "sessionid",
  "sig",
  "signature"
]);

// Omit bare "key" in JSON because objects like {"key":"theme","value":"dark"} are common.
const SENSITIVE_JSON_KEYS = new Set([
  "token",
  "access_token",
  "refresh_token",
  "id_token",
  "api_key",
  "apikey",
  "access_key",
  "secret_key",
  "private_key",
  "app_key",
  "signing_key",
  "client_secret",
  "secret",
  "password",
  "passwd",
  "pwd",
  "passcode",
  "authorization",
  "auth_token",
  "cookie",
  "cookies",
  "session",
  "session_id",
  "sessionid",
  "credential",
  "credentials",
  "jwt",
  "bearer",
  "sig",
  "signature"
]);

const INLINE_AUTH_RE = /\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{8,}/gi;

export const DEFAULT_VOLATILE_HEADERS = new Set([
  "date",
  "etag",
  "content-length",
  "age",
  "x-request-id",
  "x-trace-id",
  "x-correlation-id",
  "traceparent",
  "tracestate",
  "cf-ray",
  "cf-cache-status",
  "x-amz-request-id",
  "x-amz-id-2",
  "server-timing",
  "keep-alive",
  "connection"
]);

export function isSensitiveHeader(name) {
  const lower = String(name ?? "").trim().toLowerCase();
  if (!lower) return false;
  return (
    SENSITIVE_HEADERS.has(lower) ||
    lower.includes("token") ||
    lower.includes("secret") ||
    lower.includes("api-key") ||
    lower.includes("apikey")
  );
}

export function isSensitiveQueryKey(name) {
  const lower = String(name ?? "").trim().toLowerCase().replace(/-/g, "_");
  if (!lower) return false;
  return (
    SENSITIVE_QUERY_KEYS.has(lower) ||
    lower.includes("token") ||
    lower.includes("secret") ||
    lower.includes("password") ||
    lower.includes("api_key") ||
    lower.includes("apikey")
  );
}

export function isSensitiveJsonKey(name) {
  const lower = String(name ?? "").trim().toLowerCase().replace(/-/g, "_");
  if (!lower) return false;
  return (
    SENSITIVE_JSON_KEYS.has(lower) ||
    lower.includes("token") ||
    lower.includes("secret") ||
    lower.includes("password") ||
    lower.includes("private_key") ||
    lower.includes("api_key") ||
    lower.includes("apikey")
  );
}

export function redactQueryString(qs) {
  if (!qs) return "";
  return qs
    .split("&")
    .map((pair) => {
      const eq = pair.indexOf("=");
      if (eq < 0) return pair;
      const rawKey = pair.slice(0, eq);
      let decodedKey = rawKey;
      try {
        decodedKey = decodeURIComponent(rawKey.replace(/\+/g, " "));
      } catch {
        // Keep rawKey if percent-encoding is malformed.
      }
      if (isSensitiveQueryKey(decodedKey) || isSensitiveQueryKey(rawKey)) {
        return `${rawKey}=${REDACTED}`;
      }
      return pair;
    })
    .join("&");
}

export function redactUrl(url) {
  const text = String(url ?? "");
  const qIdx = text.indexOf("?");
  if (qIdx < 0) return text;
  const hIdx = text.indexOf("#", qIdx);
  const base = text.slice(0, qIdx);
  const qs = hIdx < 0 ? text.slice(qIdx + 1) : text.slice(qIdx + 1, hIdx);
  const hash = hIdx < 0 ? "" : text.slice(hIdx);
  return `${base}?${redactQueryString(qs)}${hash}`;
}

export function redactHeaders(headers) {
  if (!Array.isArray(headers)) return [];
  return headers.map((pair) => {
    const k = Array.isArray(pair) ? String(pair[0] ?? "") : "";
    const v = Array.isArray(pair) ? String(pair[1] ?? "") : "";
    if (isSensitiveHeader(k)) return [k, REDACTED];
    return [k, v.replace(INLINE_AUTH_RE, `$1 ${REDACTED}`)];
  });
}

export function redactJsonValue(value, depth = 0) {
  if (depth > 32 || value === null || value === undefined) return value;
  if (typeof value === "string") {
    return value.replace(INLINE_AUTH_RE, `$1 ${REDACTED}`);
  }
  if (typeof value !== "object") return value;
  if (Array.isArray(value)) {
    return value.map((item) => redactJsonValue(item, depth + 1));
  }
  const out = {};
  for (const [k, v] of Object.entries(value)) {
    if (isSensitiveJsonKey(k)) {
      out[k] = v === null || v === "" ? v : REDACTED;
    } else {
      out[k] = redactJsonValue(v, depth + 1);
    }
  }
  return out;
}

export function getHeaderValue(headers, name) {
  if (!Array.isArray(headers)) return "";
  const target = name.toLowerCase();
  for (const pair of headers) {
    if (Array.isArray(pair) && String(pair[0] ?? "").toLowerCase() === target) {
      return String(pair[1] ?? "");
    }
  }
  return "";
}

export function looksLikeJson(contentType, text) {
  const ct = String(contentType ?? "").toLowerCase();
  if (ct.includes("json")) return true;
  const trimmed = String(text ?? "").trim();
  return (trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"));
}

export function redactBodyText(text, contentType = "") {
  const raw = String(text ?? "");
  if (!raw) return "";
  const ct = String(contentType ?? "").toLowerCase();

  if (ct.includes("application/x-www-form-urlencoded")) {
    return redactQueryString(raw);
  }
  if (looksLikeJson(ct, raw)) {
    try {
      const parsed = JSON.parse(raw);
      return JSON.stringify(redactJsonValue(parsed));
    } catch {
      // Fall through to inline text redaction when truncated/invalid JSON.
    }
  }
  return raw.replace(INLINE_AUTH_RE, `$1 ${REDACTED}`);
}

export function sliceText(text, { offset = 0, maxChars = 8000, grep = "" } = {}) {
  const source = String(text ?? "");
  const limit = Math.min(Math.max(Number(maxChars) || 8000, 200), 100_000);
  const start = Math.max(Number(offset) || 0, 0);

  if (grep && String(grep).trim()) {
    const needle = String(grep).trim().toLowerCase();
    const lines = source.split(/\r?\n/);
    const hits = [];
    let matchCount = 0;
    let charCount = 0;
    let truncated = false;

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (!line.toLowerCase().includes(needle)) continue;
      matchCount++;
      // Handle minified single-line JSON/text by taking a window around each match.
      if (line.length > 400) {
        const idx = line.toLowerCase().indexOf(needle);
        const winStart = Math.max(0, idx - 120);
        const winEnd = Math.min(line.length, idx + needle.length + 240);
        const snippet = `L${i + 1}:${winStart > 0 ? "…" : ""}${line.slice(winStart, winEnd)}${winEnd < line.length ? "…" : ""}`;
        if (charCount + snippet.length > limit) {
          truncated = true;
          continue;
        }
        hits.push(snippet);
        charCount += snippet.length + 1;
      } else {
        const snippet = `L${i + 1}: ${line}`;
        if (charCount + snippet.length > limit) {
          truncated = true;
          continue;
        }
        hits.push(snippet);
        charCount += snippet.length + 1;
      }
    }
    return {
      text: hits.join("\n"),
      total_chars: source.length,
      offset: 0,
      returned_chars: hits.join("\n").length,
      truncated,
      omitted_chars: truncated ? Math.max(0, source.length - hits.join("\n").length) : 0,
      grep: String(grep).trim(),
      grep_matches: matchCount
    };
  }

  let end = Math.min(source.length, start + limit);
  // Avoid splitting a UTF-16 surrogate pair.
  if (end < source.length && source.charCodeAt(end - 1) >= 0xd800 && source.charCodeAt(end - 1) <= 0xdbff) {
    end -= 1;
  }
  const chunk = source.slice(start, end);
  const truncated = end < source.length;
  return {
    text: chunk,
    total_chars: source.length,
    offset: start,
    returned_chars: chunk.length,
    truncated,
    omitted_chars: Math.max(0, source.length - end)
  };
}

/**
 * Simple JSONPath extraction supporting dot segments, [index], ["key"], ['key'], and leading $.
 */
export function extractJsonPath(root, expr) {
  let path = String(expr ?? "").trim();
  if (!path || path === "$") return { found: true, value: root };
  if (path.startsWith("$.")) path = path.slice(2);
  else if (path.startsWith("$[")) path = path.slice(1);

  const tokens = [];
  let i = 0;
  while (i < path.length) {
    if (path[i] === ".") {
      i++;
      continue;
    }
    if (path[i] === "[") {
      i++;
      if (path[i] === '"' || path[i] === "'") {
        const quote = path[i++];
        let key = "";
        while (i < path.length && path[i] !== quote) {
          if (path[i] === "\\" && i + 1 < path.length) i++;
          key += path[i++];
        }
        if (path[i] !== quote || path[i + 1] !== "]") {
          return { found: false, error: `json_path 语法错误: ${expr}` };
        }
        i += 2;
        tokens.push(key);
      } else {
        const close = path.indexOf("]", i);
        if (close < 0) return { found: false, error: `json_path 缺少 ']': ${expr}` };
        const raw = path.slice(i, close).trim();
        if (!/^-?\d+$/.test(raw)) return { found: false, error: `json_path 索引无效: ${raw}` };
        tokens.push(Number(raw));
        i = close + 1;
      }
    } else {
      let key = "";
      while (i < path.length && path[i] !== "." && path[i] !== "[") {
        key += path[i++];
      }
      if (key) tokens.push(key);
    }
  }

  let cur = root;
  for (const tok of tokens) {
    if (cur === null || cur === undefined || typeof cur !== "object") {
      return { found: false, error: `路径 "${expr}" 在 "${String(tok)}" 处不存在` };
    }
    if (Array.isArray(cur) && typeof tok === "number") {
      const idx = tok < 0 ? cur.length + tok : tok;
      if (idx < 0 || idx >= cur.length) {
        return { found: false, error: `数组索引越界: ${tok} (length=${cur.length})` };
      }
      cur = cur[idx];
    } else if (Object.prototype.hasOwnProperty.call(cur, tok)) {
      cur = cur[tok];
    } else {
      return { found: false, error: `字段 "${String(tok)}" 不存在` };
    }
  }
  return { found: true, value: cur };
}

function headersToMap(headers, ignoreSet) {
  const map = new Map();
  for (const pair of headers || []) {
    if (!Array.isArray(pair)) continue;
    const key = String(pair[0] ?? "").toLowerCase();
    if (!key || ignoreSet.has(key)) continue;
    const val = String(pair[1] ?? "");
    if (map.has(key)) map.get(key).push(val);
    else map.set(key, [val]);
  }
  return map;
}

function diffStringMaps(leftMap, rightMap) {
  const added = {};
  const removed = {};
  const changed = {};
  const keys = new Set([...leftMap.keys(), ...rightMap.keys()]);
  for (const k of [...keys].sort()) {
    const lv = leftMap.get(k);
    const rv = rightMap.get(k);
    if (lv === undefined) {
      added[k] = rv.length === 1 ? rv[0] : rv;
    } else if (rv === undefined) {
      removed[k] = lv.length === 1 ? lv[0] : lv;
    } else {
      const ls = lv.length === 1 ? lv[0] : lv;
      const rs = rv.length === 1 ? rv[0] : rv;
      if (JSON.stringify(ls) !== JSON.stringify(rs)) {
        changed[k] = { left: ls, right: rs };
      }
    }
  }
  const out = {};
  if (Object.keys(added).length) out.added = added;
  if (Object.keys(removed).length) out.removed = removed;
  if (Object.keys(changed).length) out.changed = changed;
  return out;
}

function parseQueryMap(url, redact) {
  const cleaned = redact ? redactUrl(url) : String(url ?? "");
  const qIdx = cleaned.indexOf("?");
  if (qIdx < 0) return { base: cleaned, params: new Map() };
  const hIdx = cleaned.indexOf("#", qIdx);
  const base = cleaned.slice(0, qIdx);
  const qs = hIdx < 0 ? cleaned.slice(qIdx + 1) : cleaned.slice(qIdx + 1, hIdx);
  const params = new Map();
  for (const pair of qs.split("&")) {
    if (!pair) continue;
    const eq = pair.indexOf("=");
    const k = eq < 0 ? pair : pair.slice(0, eq);
    const v = eq < 0 ? "" : pair.slice(eq + 1);
    if (params.has(k)) params.get(k).push(v);
    else params.set(k, [v]);
  }
  return { base, params };
}

function diffJson(a, b, path, out, maxDiffs, depth = 0) {
  if (out.length >= maxDiffs || depth > 16) return;
  if (a === b) return;
  if (a === null || b === null || typeof a !== "object" || typeof b !== "object") {
    out.push({ path, left: previewValue(a), right: previewValue(b) });
    return;
  }
  const aArr = Array.isArray(a);
  const bArr = Array.isArray(b);
  if (aArr !== bArr) {
    out.push({ path, left: previewValue(a), right: previewValue(b) });
    return;
  }
  if (aArr) {
    if (a.length !== b.length) {
      out.push({ path: `${path}.length`, left: a.length, right: b.length });
    }
    const len = Math.min(a.length, b.length, 200);
    for (let i = 0; i < len && out.length < maxDiffs; i++) {
      diffJson(a[i], b[i], `${path}[${i}]`, out, maxDiffs, depth + 1);
    }
    return;
  }
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]);
  for (const k of [...keys].sort()) {
    if (out.length >= maxDiffs) break;
    const next = `${path}.${k}`;
    if (!Object.prototype.hasOwnProperty.call(a, k)) {
      out.push({ path: next, kind: "added", right: previewValue(b[k]) });
    } else if (!Object.prototype.hasOwnProperty.call(b, k)) {
      out.push({ path: next, kind: "removed", left: previewValue(a[k]) });
    } else {
      diffJson(a[k], b[k], next, out, maxDiffs, depth + 1);
    }
  }
}

function previewValue(v) {
  if (typeof v === "string" && v.length > 240) return v.slice(0, 240) + `…(${v.length} chars)`;
  if (v && typeof v === "object") {
    const s = JSON.stringify(v);
    if (s.length > 240) return s.slice(0, 240) + `…(${s.length} chars)`;
  }
  return v;
}

function diffBody(leftText, leftCt, rightText, rightCt, maxDiffs = 80) {
  if (leftText === rightText) return { identical: true };
  if (looksLikeJson(leftCt, leftText) && looksLikeJson(rightCt, rightText)) {
    try {
      const lj = JSON.parse(leftText);
      const rj = JSON.parse(rightText);
      const changes = [];
      diffJson(lj, rj, "$", changes, maxDiffs + 1);
      const truncated = changes.length > maxDiffs;
      return {
        identical: changes.length === 0,
        mode: "json",
        changes: truncated ? changes.slice(0, maxDiffs) : changes,
        truncated
      };
    } catch {
      // Fall through to text diff.
    }
  }
  const lLines = leftText.split(/\r?\n/);
  const rLines = rightText.split(/\r?\n/);
  const maxLines = Math.min(Math.max(lLines.length, rLines.length), 200);
  const lineDiffs = [];
  for (let i = 0; i < maxLines && lineDiffs.length < 40; i++) {
    const ll = lLines[i];
    const rl = rLines[i];
    if (ll !== rl) {
      lineDiffs.push({
        line: i + 1,
        left: ll === undefined ? null : ll.slice(0, 300),
        right: rl === undefined ? null : rl.slice(0, 300)
      });
    }
  }
  return {
    identical: false,
    mode: "text",
    left_chars: leftText.length,
    right_chars: rightText.length,
    line_diffs: lineDiffs,
    truncated: Math.max(lLines.length, rLines.length) > maxLines || lineDiffs.length >= 40
  };
}

export function diffFlowDetails(left, right, { redact = true, includeVolatileHeaders = false, maxDiffs = 80 } = {}) {
  const ignore = includeVolatileHeaders ? new Set() : DEFAULT_VOLATILE_HEADERS;
  const lUrl = parseQueryMap(left.url, redact);
  const rUrl = parseQueryMap(right.url, redact);

  const lReqHeaders = redact ? redactHeaders(left.req_headers) : left.req_headers || [];
  const rReqHeaders = redact ? redactHeaders(right.req_headers) : right.req_headers || [];
  const lResHeaders = redact ? redactHeaders(left.res_headers) : left.res_headers || [];
  const rResHeaders = redact ? redactHeaders(right.res_headers) : right.res_headers || [];

  const lReqCt = getHeaderValue(left.req_headers, "content-type");
  const rReqCt = getHeaderValue(right.req_headers, "content-type");
  const lResCt = left.content_type || getHeaderValue(left.res_headers, "content-type");
  const rResCt = right.content_type || getHeaderValue(right.res_headers, "content-type");

  const lReqBody = redact ? redactBodyText(left.req_body_text, lReqCt) : String(left.req_body_text ?? "");
  const rReqBody = redact ? redactBodyText(right.req_body_text, rReqCt) : String(right.req_body_text ?? "");
  const lResBody = redact ? redactBodyText(left.res_body_text, lResCt) : String(right.res_body_text ?? "");
  const rResBody = redact ? redactBodyText(right.res_body_text, rResCt) : String(right.res_body_text ?? "");

  return {
    redacted: redact,
    meta: {
      method: left.method === right.method ? { same: left.method } : { left: left.method, right: right.method },
      base_url: lUrl.base === rUrl.base ? { same: lUrl.base } : { left: lUrl.base, right: rUrl.base },
      status: left.status === right.status ? { same: left.status } : { left: left.status, right: right.status },
      duration_ms: {
        left: left.duration_ms,
        right: right.duration_ms,
        delta: (right.duration_ms || 0) - (left.duration_ms || 0)
      },
      res_size: {
        left: left.res_size,
        right: right.res_size,
        delta: (right.res_size || 0) - (left.res_size || 0)
      }
    },
    query_diff: diffStringMaps(lUrl.params, rUrl.params),
    req_headers_diff: diffStringMaps(headersToMap(lReqHeaders, ignore), headersToMap(rReqHeaders, ignore)),
    res_headers_diff: diffStringMaps(headersToMap(lResHeaders, ignore), headersToMap(rResHeaders, ignore)),
    req_body_diff: diffBody(lReqBody, lReqCt, rReqBody, rReqCt, maxDiffs),
    res_body_diff: diffBody(lResBody, lResCt, rResBody, rResCt, maxDiffs)
  };
}

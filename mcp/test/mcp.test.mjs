import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { mkdtempSync, readFileSync, rmSync, existsSync } from "node:fs";
import { join, dirname } from "node:path";
import { tmpdir } from "node:os";
import { fileURLToPath } from "node:url";

import { DeviceStore, normalizeAddress } from "../src/store.mjs";
import {
  REDACTED,
  diffFlowDetails,
  extractJsonPath,
  redactBodyText,
  redactHeaders,
  redactUrl,
  sliceText
} from "../src/redact.mjs";
import { parseArgs } from "../src/index.mjs";

const __dirname = dirname(fileURLToPath(import.meta.url));
const ENTRY = join(__dirname, "..", "src", "index.mjs");

function makeTempDir() {
  return mkdtempSync(join(tmpdir(), "skynet-mcp-test-"));
}

function createMockPhone({ deviceId, deviceName, pairingCode, apps, flows, details, pending = [] }) {
  let validToken = "";
  let capture = {
    capturing: false,
    mode: "whitelist",
    targetUids: apps.length ? [apps[0].uid] : [],
    bypassHosts: [],
    blockQuic: true,
    portMode: "standard",
    customPorts: [80, 443, 8080, 8443],
    flowCount: flows.length,
    pendingBreakpoints: pending.length
  };
  let rewriteRules = [];
  let breakpointRules = [];
  let nextRuleId = 1;
  let networkConfig = {
    upstreamProxy: { enabled: false, scheme: "http", host: "", port: 7890, username: "", password: "" },
    hostMappings: [],
    hostMappingsText: "",
    ignoreUpstreamTlsErrors: false
  };
  let autoBypassHosts = ["pinned.example.com"];
  const annotations = new Map();
  let sessions = [];
  let nextSessionId = 1;
  const recorded = {
    lastFilter: null,
    lastReplay: null,
    lastResolve: null,
    lastCaptureUpdate: null,
    lastNetworkUpdate: null,
    lastImportedHar: null,
    cleared: 0
  };

  const server = http.createServer((req, res) => {
    const urlObj = new URL(req.url, "http://127.0.0.1");
    const path = urlObj.pathname;
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      const rawBody = Buffer.concat(chunks).toString("utf8");
      const jsonBody = rawBody ? (() => { try { return JSON.parse(rawBody); } catch { return null; } })() : null;
      const send = (status, data, ct = "application/json; charset=utf-8") => {
        res.writeHead(status, { "Content-Type": ct });
        res.end(typeof data === "string" ? data : JSON.stringify(data));
      };
      const authHeader = req.headers.authorization || "";
      const isAuthed = Boolean(validToken) && authHeader === `Bearer ${validToken}`;

      if (path === "/remote-api/v1/device" && req.method === "GET") {
        return send(200, {
          deviceId,
          deviceName,
          addresses: ["127.0.0.1"],
          port: server.address().port,
          appVersion: "1.0.0-test",
          paired: isAuthed,
          pairingRequired: !isAuthed
        });
      }
      if (path === "/remote-api/v1/pair" && req.method === "POST") {
        if (jsonBody?.code !== pairingCode) {
          return send(401, { error: "配对码错误或已失效" });
        }
        validToken = `tok_${deviceId}_${Math.random().toString(16).slice(2)}`;
        return send(200, {
          token: validToken,
          deviceId,
          deviceName,
          addresses: ["127.0.0.1"],
          port: server.address().port
        });
      }
      if (!isAuthed) return send(401, { error: "需要先使用配对码连接此设备" });

      if (path === "/remote-api/v1/capture" && req.method === "GET") {
        return send(200, capture);
      }
      if (path === "/remote-api/v1/capture" && req.method === "PUT") {
        recorded.lastCaptureUpdate = jsonBody;
        capture = { ...capture, ...jsonBody };
        return send(200, capture);
      }
      if (path === "/remote-api/v1/network" && req.method === "GET") {
        return send(200, networkConfig);
      }
      if (path === "/remote-api/v1/network" && req.method === "PUT") {
        recorded.lastNetworkUpdate = jsonBody;
        networkConfig = { ...networkConfig, ...jsonBody };
        return send(200, networkConfig);
      }
      if (path === "/remote-api/v1/diagnostics" && req.method === "GET") {
        return send(200, {
          daemonOnline: true,
          daemonVersion: "0.1.0",
          capturing: capture.capturing,
          rootAvailable: true,
          lsposedActive: true,
          caInfo: { exists: true, subject_hash_name: "a1b2c3d4.0", sha256_fingerprint: "AA:BB" },
          caSystemReady: true,
          caSystemDetails: "ok",
          autoBypassHosts,
          protobufSchemaFiles: 2,
          activeSessions: 1
        });
      }
      if (path === "/remote-api/v1/bypass/auto" && req.method === "DELETE") {
        const cleared = autoBypassHosts.length;
        autoBypassHosts = [];
        return send(200, { ok: true, cleared });
      }
      if (path === "/remote-api/v1/annotations" && req.method === "PUT") {
        annotations.set(`${jsonBody.id}:${jsonBody.timestampMs}`, jsonBody);
        return send(200, jsonBody);
      }
      if (path === "/remote-api/v1/sessions" && req.method === "GET") {
        return send(200, { sessions });
      }
      if (path === "/remote-api/v1/sessions/save" && req.method === "POST") {
        const s = {
          id: `sess_${nextSessionId++}`,
          name: jsonBody?.name || "auto",
          note: jsonBody?.note || "",
          created_at_ms: Date.now(),
          updated_at_ms: Date.now(),
          flow_count: flows.length,
          size_bytes: 512,
          source: "capture"
        };
        sessions.unshift(s);
        return send(200, s);
      }
      if (path.startsWith("/remote-api/v1/sessions/") && path.endsWith("/load") && req.method === "POST") {
        const id = path.split("/")[4];
        const s = sessions.find((x) => x.id === id);
        if (!s) return send(404, { error: "not found" });
        return send(200, { ok: true, loaded: s.flow_count, total: flows.length, session: s });
      }
      if (path.startsWith("/remote-api/v1/sessions/") && req.method === "PUT") {
        const id = path.split("/").pop();
        const s = sessions.find((x) => x.id === id);
        if (!s) return send(404, { error: "not found" });
        if (jsonBody?.name) s.name = jsonBody.name;
        if (jsonBody?.note !== undefined) s.note = jsonBody.note;
        return send(200, s);
      }
      if (path.startsWith("/remote-api/v1/sessions/") && req.method === "DELETE") {
        const id = path.split("/").pop();
        sessions = sessions.filter((x) => x.id !== id);
        return send(200, { ok: true });
      }
      if (path === "/remote-api/v1/flows/import/har" && req.method === "POST") {
        recorded.lastImportedHar = rawBody;
        const parsed = JSON.parse(rawBody);
        const count = (parsed?.log?.entries || []).length;
        return send(200, { ok: true, imported: count, total: flows.length + count });
      }
      if (path === "/remote-api/v1/apps" && req.method === "GET") {
        const inc = urlObj.searchParams.get("include_system") === "true";
        return send(200, { apps: inc ? apps : apps.filter((a) => !a.isSystem) });
      }
      if (path === "/remote-api/v1/flows/filter" && req.method === "POST") {
        recorded.lastFilter = jsonBody;
        const appMap = new Map(apps.map((a) => [a.uid, a.appName]));
        const hostCounts = new Map();
        const appCounts = new Map();
        for (const f of flows) {
          hostCounts.set(f.host, (hostCounts.get(f.host) || 0) + 1);
          appCounts.set(f.uid, (appCounts.get(f.uid) || 0) + 1);
        }
        return send(200, {
          flows,
          total: flows.length,
          matched: flows.length,
          topHosts: [...hostCounts.entries()].map(([host, count]) => ({ host, count })),
          capturedApps: [...appCounts.entries()].map(([uid, count]) => ({
            uid,
            appName: appMap.get(uid) || `uid:${uid}`,
            count
          })),
          annotations: [...annotations.values()]
        });
      }
      if (path === "/remote-api/v1/flows" && req.method === "DELETE") {
        recorded.cleared += flows.length;
        const count = flows.length;
        flows.length = 0;
        capture.flowCount = 0;
        return send(200, { ok: true, cleared: count });
      }
      if (path === "/remote-api/v1/flows/export/har") {
        const entries = flows.map((f) => ({
          startedDateTime: new Date(f.timestamp_ms).toISOString(),
          request: { method: f.method, url: urlObj.searchParams.get("redact") === "true" ? redactUrl(f.url) : f.url },
          response: { status: f.status }
        }));
        return send(200, { log: { version: "1.2", creator: { name: "SkyNet", version: "0.1.0" }, entries } });
      }
      if (path.startsWith("/remote-api/v1/flows/") && req.method === "GET") {
        const id = Number(path.split("/").pop());
        const detail = details[id];
        if (!detail) return send(404, { error: "记录不存在" });
        const ann = annotations.get(`${detail.id}:${detail.timestamp_ms || 0}`);
        return send(200, {
          ...detail,
          ...(ann ? { marker: ann.marker, comment: ann.comment } : {}),
          ...(urlObj.searchParams.get("decode") === "true" && detail.decoded_res_preview
            ? { decoded_res_preview: detail.decoded_res_preview }
            : {})
        });
      }
      if (path === "/remote-api/v1/replay" && req.method === "POST") {
        recorded.lastReplay = jsonBody;
        return send(200, {
          ok: true,
          status: 201,
          duration_ms: 42,
          res_headers: [
            ["content-type", "application/json"],
            ["set-cookie", "sid=fresh-secret-cookie; HttpOnly"]
          ],
          res_body_text: JSON.stringify({ replayed: true, access_token: "new-secret-tok", ok: "yes" }),
          res_body_base64: Buffer.from("ignored").toString("base64")
        });
      }
      if (path === "/remote-api/v1/rules/rewrite" && req.method === "GET") {
        return send(200, { rules: rewriteRules });
      }
      if (path === "/remote-api/v1/rules/rewrite" && req.method === "POST") {
        const rule = { ...jsonBody, id: jsonBody.id || nextRuleId++ };
        const idx = rewriteRules.findIndex((r) => r.id === rule.id);
        if (idx >= 0) rewriteRules[idx] = rule;
        else rewriteRules.push(rule);
        return send(200, rule);
      }
      if (path.startsWith("/remote-api/v1/rules/rewrite/") && path.endsWith("/toggle")) {
        const id = Number(path.split("/")[5]);
        const rule = rewriteRules.find((r) => r.id === id);
        if (!rule) return send(404, { error: "not found" });
        rule.enabled = !rule.enabled;
        return send(200, rule);
      }
      if (path.startsWith("/remote-api/v1/rules/rewrite/") && req.method === "DELETE") {
        const id = Number(path.split("/").pop());
        rewriteRules = rewriteRules.filter((r) => r.id !== id);
        return send(200, { ok: true });
      }
      if (path === "/remote-api/v1/breakpoints/rules" && req.method === "GET") {
        return send(200, { rules: breakpointRules });
      }
      if (path === "/remote-api/v1/breakpoints/rules" && req.method === "POST") {
        const rule = { ...jsonBody, id: jsonBody.id || nextRuleId++ };
        breakpointRules.push(rule);
        return send(200, rule);
      }
      if (path === "/remote-api/v1/breakpoints/pending" && req.method === "GET") {
        return send(200, { pending });
      }
      if (path.startsWith("/remote-api/v1/breakpoints/pending/") && path.endsWith("/resolve")) {
        recorded.lastResolve = jsonBody;
        return send(200, { ok: true });
      }
      return send(404, { error: `unknown route ${req.method} ${path}` });
    });
  });

  return {
    server,
    recorded,
    invalidate() {
      validToken = "";
    },
    start() {
      return new Promise((resolve) => {
        server.listen(0, "127.0.0.1", () => resolve(`127.0.0.1:${server.address().port}`));
      });
    },
    stop() {
      return new Promise((resolve) => server.close(resolve));
    }
  };
}

class StdioClient {
  constructor(args = [], env = {}) {
    this.proc = spawn(process.execPath, [ENTRY, ...args], {
      env: { ...process.env, ...env },
      stdio: ["pipe", "pipe", "pipe"]
    });
    this.nextId = 1;
    this.pending = new Map();
    this.stderr = "";
    this.parseErrors = [];

    this.proc.stderr.on("data", (chunk) => {
      this.stderr += chunk.toString("utf8");
    });
    this.rl = createInterface({ input: this.proc.stdout, crlfDelay: Infinity });
    this.rl.on("line", (line) => {
      if (!line.trim()) return;
      let msg;
      try {
        msg = JSON.parse(line);
      } catch (err) {
        this.parseErrors.push({ line, err });
        return;
      }
      const key = Object.prototype.hasOwnProperty.call(msg, "id") ? msg.id : "__null__";
      const waiter = this.pending.get(key);
      if (waiter) {
        this.pending.delete(key);
        waiter.resolve(msg);
      }
    });
  }

  request(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`RPC timeout for ${method}. stderr=${this.stderr}`));
      }, 5000);
      this.pending.set(id, {
        resolve: (msg) => {
          clearTimeout(timer);
          resolve(msg);
        }
      });
      this.proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
    });
  }

  notify(method, params = {}) {
    this.proc.stdin.write(JSON.stringify({ jsonrpc: "2.0", method, params }) + "\n");
  }

  sendRaw(raw) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("raw timeout")), 5000);
      this.pending.set(null, {
        resolve: (msg) => {
          clearTimeout(timer);
          resolve(msg);
        }
      });
      this.proc.stdin.write(raw + "\n");
    });
  }

  async callTool(name, args = {}) {
    const res = await this.request("tools/call", { name, arguments: args });
    assert.ok(!res.error, `Unexpected RPC error for ${name}: ${JSON.stringify(res.error)}`);
    const text = res.result.content[0].text;
    return { isError: Boolean(res.result.isError), data: JSON.parse(text) };
  }

  close() {
    return new Promise((resolve) => {
      this.proc.once("exit", resolve);
      this.proc.stdin.end();
    });
  }
}

test("normalizeAddress handles common inputs and rejects invalid schemes", () => {
  assert.equal(normalizeAddress("192.168.1.23"), "http://192.168.1.23:18082");
  assert.equal(normalizeAddress("192.168.1.23:19000"), "http://192.168.1.23:19000");
  assert.equal(normalizeAddress("http://127.0.0.1:18082/"), "http://127.0.0.1:18082");
  assert.equal(normalizeAddress("https://skynet.local/path"), "https://skynet.local");
  assert.equal(normalizeAddress("[::1]"), "http://[::1]:18082");
  assert.throws(() => normalizeAddress(""));
  assert.throws(() => normalizeAddress("ftp://192.168.1.2"));
});

test("parseArgs respects CLI flags and custom env", () => {
  const fromEnv = parseArgs([], {
    SKYNET_MCP_ENABLE_WRITE: "true",
    SKYNET_MCP_ALLOW_SECRETS: "1",
    SKYNET_MCP_TIMEOUT_MS: "5000"
  });
  assert.equal(fromEnv.enableWrite, true);
  assert.equal(fromEnv.allowSecrets, true);
  assert.equal(fromEnv.timeoutMs, 5000);

  const fromFlags = parseArgs(["--enable-replay", "--device", "phoneA", "--timeout", "2500"], {});
  assert.equal(fromFlags.enableWrite, false);
  assert.equal(fromFlags.enableReplay, true);
  assert.equal(fromFlags.defaultDevice, "phoneA");
  assert.equal(fromFlags.timeoutMs, 2500);

  assert.throws(() => parseArgs(["--unknown"], {}));
  assert.throws(() => parseArgs(["--timeout", "100"], {}));
});

test("redaction matches daemon rules and handles JSON, form, inline Bearer, and slicing", () => {
  assert.equal(
    redactUrl("https://api.example.com/v1?page=1&token=abc&api_key=xyz#top"),
    `https://api.example.com/v1?page=1&token=${REDACTED}&api_key=${REDACTED}#top`
  );
  assert.deepEqual(
    redactHeaders([
      ["Authorization", "Bearer secret12345"],
      ["Cookie", "sid=1"],
      ["X-Custom-Token", "t"],
      ["X-Note", "uses Bearer eyJhbGciOiJIUzI1NiJ9 inside"]
    ]),
    [
      ["Authorization", REDACTED],
      ["Cookie", REDACTED],
      ["X-Custom-Token", REDACTED],
      ["X-Note", `uses Bearer ${REDACTED} inside`]
    ]
  );

  const jsonRedacted = JSON.parse(
    redactBodyText(
      JSON.stringify({ key: "theme", value: "dark", password: "pw", nested: { accessToken: "tok", ok: true } }),
      "application/json"
    )
  );
  assert.equal(jsonRedacted.key, "theme");
  assert.equal(jsonRedacted.password, REDACTED);
  assert.equal(jsonRedacted.nested.accessToken, REDACTED);
  assert.equal(jsonRedacted.nested.ok, true);

  assert.equal(
    redactBodyText("user=alice&password=secret&client_token=123", "application/x-www-form-urlencoded"),
    `user=alice&password=${REDACTED}&client_token=${REDACTED}`
  );

  const jp = extractJsonPath({ data: { items: [{ "x-id": 1 }, { "x-id": 2 }] } }, '$.data.items[-1]["x-id"]');
  assert.deepEqual(jp, { found: true, value: 2 });

  const sliced = sliceText("a".repeat(250) + "😀" + "b".repeat(50), { maxChars: 251 });
  assert.equal(sliced.truncated, true);
  assert.ok(!/[\uD800-\uDBFF]$/.test(sliced.text), "must not split surrogate pair");

  const grepped = sliceText("line1\nERROR: boom\nline3", { grep: "error" });
  assert.equal(grepped.grep_matches, 1);
  assert.match(grepped.text, /L2: ERROR: boom/);
});

test("diffFlowDetails ignores volatile headers by default and redacts secrets", () => {
  const diff = diffFlowDetails(
    {
      method: "POST",
      url: "https://api.example.com/v1?a=1&token=aaa",
      status: 200,
      duration_ms: 100,
      res_size: 20,
      req_headers: [["date", "t1"], ["authorization", "Bearer secret-one"], ["x-env", "prod"]],
      res_headers: [["content-type", "application/json"]],
      req_body_text: JSON.stringify({ id: 1, password: "p1" }),
      res_body_text: JSON.stringify({ ok: true, count: 1 })
    },
    {
      method: "POST",
      url: "https://api.example.com/v1?a=2&token=bbb",
      status: 500,
      duration_ms: 350,
      res_size: 30,
      req_headers: [["date", "t2"], ["authorization", "Bearer secret-two"], ["x-env", "stage"]],
      res_headers: [["content-type", "application/json"]],
      req_body_text: JSON.stringify({ id: 1, password: "p2" }),
      res_body_text: JSON.stringify({ ok: false, count: 2 })
    }
  );
  assert.deepEqual(diff.query_diff, { changed: { a: { left: "1", right: "2" } } });
  assert.deepEqual(diff.req_headers_diff, { changed: { "x-env": { left: "prod", right: "stage" } } });
  assert.equal(diff.req_body_diff.identical, true);
  assert.equal(diff.res_body_diff.identical, false);
  assert.equal(diff.res_body_diff.changes.length, 2);
});

test("DeviceStore persists, reloads, and resolves aliases", () => {
  const dir = makeTempDir();
  try {
    const configPath = join(dir, "devices.json");
    const store = new DeviceStore({ configPath });
    store.upsert({ deviceId: "dev-aaa111", deviceName: "Pixel", alias: "A", address: "10.0.0.1", token: "t1" });
    store.upsert({ deviceId: "dev-bbb222", deviceName: "Xiaomi", alias: "B", address: "10.0.0.2", token: "t2" });

    const reloaded = new DeviceStore({ configPath });
    assert.equal(reloaded.resolveSingle("a").deviceId, "dev-aaa111");
    assert.equal(reloaded.resolveSingle("dev-bbb").deviceId, "dev-bbb222");
    assert.equal(reloaded.resolveMany("all").length, 2);
    assert.throws(() => reloaded.resolveSingle("all"));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("full stdio MCP E2E across two mock phones (read-only, fault isolation, write & secrets gates)", async () => {
  const dir = makeTempDir();
  const configPath = join(dir, "mcp-devices.json");
  const exportDir = join(dir, "exports");
  const now = Date.now();
  const bigBody = JSON.stringify({
    data: { token: "super-secret-json-token", items: Array.from({ length: 40 }, (_, i) => ({ i, label: `item-${i}-${"x".repeat(40)}` })) }
  });

  const phoneA = createMockPhone({
    deviceId: "dev-a",
    deviceName: "Xiaomi 11",
    pairingCode: "111111",
    apps: [
      { uid: 10234, packageName: "com.example.shop", appName: "Shop", isSystem: false },
      { uid: 1000, packageName: "android", appName: "Android System", isSystem: true }
    ],
    flows: [
      {
        id: 101, uid: 10234, method: "POST", host: "api.shop.com",
        path: "/v1/login?token=leakA", url: "https://api.shop.com/v1/login?token=leakA",
        protocol: "HTTP/1.1", status: 200, content_type: "application/json",
        req_size: 40, res_size: bigBody.length, duration_ms: 120, timestamp_ms: now - 3000
      },
      {
        id: 102, uid: 10234, method: "GET", host: "api.shop.com",
        path: "/v1/feed", url: "https://api.shop.com/v1/feed",
        protocol: "HTTP/1.1", status: 500, content_type: "application/json",
        req_size: 10, res_size: 80, duration_ms: 850, timestamp_ms: now - 1000
      }
    ],
    details: {
      101: {
        id: 101, uid: 10234, method: "POST", host: "api.shop.com",
        path: "/v1/login?token=leakA", url: "https://api.shop.com/v1/login?token=leakA",
        protocol: "HTTP/1.1", status: 200, content_type: "application/json",
        req_size: 40, res_size: bigBody.length, duration_ms: 120, timestamp_ms: now - 3000,
        req_headers: [
          ["content-type", "application/json"],
          ["authorization", "Bearer real-token-A"],
          ["content-length", "40"]
        ],
        res_headers: [["content-type", "application/json"], ["set-cookie", "sid=cookieA"]],
        req_body_text: JSON.stringify({ user: "alice", password: "my-password" }),
        req_body_base64: Buffer.from(JSON.stringify({ user: "alice", password: "my-password" })).toString("base64"),
        res_body_text: bigBody,
        res_body_base64: Buffer.from(bigBody).toString("base64"),
        ws_frames: []
      }
    },
    pending: [
      {
        id: 7, phase: "response", method: "GET", url: "https://api.shop.com/v1/pay?token=p",
        status: 200, headers: [["authorization", "Bearer bp-secret"], ["x-keep", "yes"]],
        body_text: JSON.stringify({ ok: true, secret: "hidden" }), created_at_ms: now - 500
      }
    ]
  });

  const phoneB = createMockPhone({
    deviceId: "dev-b",
    deviceName: "Pixel 8",
    pairingCode: "222222",
    apps: [{ uid: 10234, packageName: "com.example.chat", appName: "Chat", isSystem: false }],
    flows: [
      {
        id: 101, uid: 10234, method: "POST", host: "api.shop.com",
        path: "/v1/login?token=leakB&v=2", url: "https://api.shop.com/v1/login?token=leakB&v=2",
        protocol: "HTTP/1.1", status: 401, content_type: "application/json",
        req_size: 40, res_size: 30, duration_ms: 90, timestamp_ms: now - 2000
      }
    ],
    details: {
      101: {
        id: 101, uid: 10234, method: "POST", host: "api.shop.com",
        path: "/v1/login?token=leakB&v=2", url: "https://api.shop.com/v1/login?token=leakB&v=2",
        protocol: "HTTP/1.1", status: 401, content_type: "application/json",
        req_size: 40, res_size: 30, duration_ms: 90, timestamp_ms: now - 2000,
        req_headers: [["content-type", "application/json"], ["authorization", "Bearer real-token-B"]],
        res_headers: [["content-type", "application/json"]],
        req_body_text: JSON.stringify({ user: "alice", password: "other-password" }),
        res_body_text: JSON.stringify({ error: "unauthorized" }),
        ws_frames: []
      }
    }
  });

  const addrA = await phoneA.start();
  const addrB = await phoneB.start();

  // ---- Phase 1: default read-only, redacted ----
  const ro = new StdioClient(["--config", configPath, "--export-dir", exportDir]);
  try {
    const init = await ro.request("initialize", { protocolVersion: "2025-06-18", clientInfo: { name: "test", version: "1" } });
    assert.equal(init.result.protocolVersion, "2025-06-18");
    assert.equal(init.result.serverInfo.name, "skynet-mcp");
    ro.notify("notifications/initialized");

    const ping = await ro.request("ping");
    assert.deepEqual(ping.result, {});

    const toolList = await ro.request("tools/list");
    const names = new Set(toolList.result.tools.map((t) => t.name));
    assert.ok(names.has("pair_device"));
    assert.ok(names.has("get_diagnostics"));
    assert.ok(names.has("list_sessions"));
    assert.ok(names.has("search_flows"));
    assert.ok(names.has("get_flow_detail"));
    assert.ok(names.has("diff_flows"));
    assert.ok(!names.has("replay_request"));
    assert.ok(!names.has("set_capture"));
    assert.ok(!names.has("configure_network"));
    assert.ok(!names.has("manage_session"));
    assert.ok(!names.has("import_har"));
    assert.ok(!names.has("clear_flows"));

    // Bad pairing code
    const badPair = await ro.callTool("pair_device", { host: addrA, code: "999999" });
    assert.equal(badPair.isError, true);

    // Pair both devices
    const pA = await ro.callTool("pair_device", { host: addrA, code: "111111", alias: "A" });
    assert.equal(pA.isError, false);
    assert.equal(pA.data.token, undefined);
    const pB = await ro.callTool("pair_device", { host: addrB, code: "222222", alias: "B" });
    assert.equal(pB.isError, false);

    // List devices with live probe
    const listed = await ro.callTool("list_devices");
    assert.equal(listed.data.devices.length, 2);
    assert.ok(listed.data.devices.every((d) => d.status === "online"));

    // Aggregated search with pagination, redaction, distinct colliding IDs & UIDs
    const page1 = await ro.callTool("search_flows", { limit: 2, offset: 0 });
    assert.equal(page1.data.matched, 3);
    assert.equal(page1.data.has_more, true);
    assert.equal(page1.data.flows.length, 2);
    assert.equal(page1.data.flows[0].id, 102);
    assert.equal(page1.data.flows[1].device_id, "dev-b");
    assert.equal(page1.data.flows[1].app_name, "Chat");
    assert.match(page1.data.flows[1].url, /token=\[REDACTED\]/);

    // since_id rejected in multi-device query
    const badSince = await ro.callTool("search_flows", { since_id: 100 });
    assert.equal(badSince.isError, true);

    // app filter combined with query expression
    await ro.callTool("search_flows", { device: "A", query: "~c 200 | ~c 500", app: "Shop" });
    assert.equal(phoneA.recorded.lastFilter.query, '(~c 200 | ~c 500) & ~app "Shop"');

    // Summarize traffic
    const sum = await ro.callTool("summarize_traffic");
    assert.equal(sum.data.matched, 3);
    assert.equal(sum.data.status_distribution["5xx"], 1);
    assert.equal(sum.data.status_distribution["4xx"], 1);
    assert.equal(sum.data.slow_requests.length, 1);

    // Flow detail redaction + truncation + json_path redaction + base64 omission
    const detail = await ro.callTool("get_flow_detail", { device: "A", flow_id: 101, max_body_chars: 300 });
    assert.equal(detail.data.redacted, true);
    assert.equal(detail.data.res_body.base64_omitted, true);
    assert.equal(detail.data.res_body.truncated, true);
    assert.deepEqual(
      detail.data.req_headers.find(([k]) => k === "authorization"),
      ["authorization", REDACTED]
    );
    assert.ok(!detail.data.req_body.text.includes("my-password"));

    const jpSecret = await ro.callTool("get_flow_detail", {
      device: "A", flow_id: 101, section: "response", json_path: "$.data.token"
    });
    assert.equal(jpSecret.data.res_body.text, REDACTED);

    // Refuses include_secrets without --allow-secrets
    const denied = await ro.callTool("get_flow_detail", { device: "A", flow_id: 101, include_secrets: true });
    assert.equal(denied.isError, true);

    // Cross-device diff on colliding flow ID 101
    const diff = await ro.callTool("diff_flows", {
      left: { device: "A", flow_id: 101 },
      right: { device: "B", flow_id: 101 }
    });
    assert.deepEqual(diff.data.meta.status, { left: 200, right: 401 });
    assert.deepEqual(diff.data.query_diff, { added: { v: "2" } });
    assert.equal(diff.data.req_body_diff.identical, true);

    // list_rules redacts pending breakpoint
    const rules = await ro.callTool("list_rules", { device: "A", kind: "pending" });
    const pendingBp = rules.data.devices[0].pending_breakpoints[0];
    assert.match(pendingBp.url, /token=\[REDACTED\]/);
    assert.ok(!pendingBp.body_text.includes("hidden"));

    // get_diagnostics reports CA/LSPosed/auto_bypass
    const diag = await ro.callTool("get_diagnostics", { device: "A" });
    assert.equal(diag.isError, false);
    assert.equal(diag.data.devices[0].caSystemReady, true);
    assert.deepEqual(diag.data.devices[0].autoBypassHosts, ["pinned.example.com"]);

    // export_har refuses redact=false and sanitizes traversal filename
    const harDenied = await ro.callTool("export_har", { redact: false });
    assert.equal(harDenied.isError, true);
    const har = await ro.callTool("export_har", { filename: "../../escape-attempt.har" });
    assert.equal(har.isError, false);
    assert.equal(dirname(har.data.path), exportDir);
    assert.equal(existsSync(har.data.path), true);
    assert.equal(JSON.parse(readFileSync(har.data.path, "utf8")).log.entries.length, 3);

    // 401 isolation: invalidate Phone B -> Phone A still succeeds
    phoneB.invalidate();
    const isolated = await ro.callTool("search_flows");
    assert.equal(isolated.isError, false);
    assert.equal(isolated.data.flows.length, 2);
    assert.equal(isolated.data.errors.length, 1);
    assert.equal(isolated.data.errors[0].code, "UNAUTHORIZED");

    // Resources & Prompts
    const resList = await ro.request("resources/list");
    assert.equal(resList.result.resources.length, 2);
    const syntax = await ro.request("resources/read", { uri: "skynet://filter-syntax" });
    assert.match(syntax.result.contents[0].text, /FlowFilterEngine/);
    const devRes = await ro.request("resources/read", { uri: "skynet://devices" });
    assert.ok(!devRes.result.contents[0].text.includes("tok_"));

    const promptList = await ro.request("prompts/list");
    assert.equal(promptList.result.prompts.length, 3);
    const prompt = await ro.request("prompts/get", { name: "diagnose-failures", arguments: { app: "Shop" } });
    assert.match(prompt.result.messages[0].content.text, /Shop/);

    // Protocol errors
    const unknown = await ro.request("tools/call", { name: "nope", arguments: {} });
    assert.equal(unknown.error.code, -32602);
    const parseErr = await ro.sendRaw("{not-json");
    assert.equal(parseErr.error.code, -32700);

    assert.equal(ro.parseErrors.length, 0, "stdout must contain only valid JSON-RPC lines");
  } finally {
    await ro.close();
  }

  // ---- Phase 2: --enable-write --allow-secrets ----
  const rw = new StdioClient(["--config", configPath, "--export-dir", exportDir, "--enable-write", "--allow-secrets"]);
  try {
    await rw.request("initialize", { protocolVersion: "2024-11-05" });
    const toolList = await rw.request("tools/list");
    const names = new Set(toolList.result.tools.map((t) => t.name));
    assert.ok(names.has("replay_request"));
    assert.ok(names.has("set_capture"));
    assert.ok(names.has("configure_network"));
    assert.ok(names.has("annotate_flow"));
    assert.ok(names.has("manage_session"));
    assert.ok(names.has("import_har"));
    assert.ok(names.has("manage_rewrite_rule"));
    assert.ok(names.has("manage_breakpoint"));
    assert.ok(names.has("clear_flows"));

    // include_secrets works when --allow-secrets is set
    const unredacted = await rw.callTool("get_flow_detail", { device: "A", flow_id: 101, include_secrets: true });
    assert.deepEqual(
      unredacted.data.req_headers.find(([k]) => k === "authorization"),
      ["authorization", "Bearer real-token-A"]
    );

    // replay_request clones original real auth header internally while redacting response
    const replay = await rw.callTool("replay_request", {
      device: "A",
      from_flow_id: 101,
      set_headers: { "X-Debug": "1" },
      body: JSON.stringify({ user: "bob" })
    });
    assert.equal(replay.isError, false);
    assert.equal(replay.data.status, 201);
    assert.ok(phoneA.recorded.lastReplay.headers.some(([k, v]) => k === "authorization" && v === "Bearer real-token-A"));
    assert.ok(!phoneA.recorded.lastReplay.headers.some(([k]) => k.toLowerCase() === "content-length"));
    assert.ok(!replay.data.res_body.text.includes("new-secret-tok"));

    // set_capture resolves package names to UIDs
    const cap = await rw.callTool("set_capture", {
      device: "A",
      capturing: true,
      mode: "whitelist",
      target_packages: ["com.example.shop"]
    });
    assert.equal(cap.isError, false);
    assert.deepEqual(phoneA.recorded.lastCaptureUpdate.targetUids, [10234]);

    // manage_rewrite_rule CRUD
    const created = await rw.callTool("manage_rewrite_rule", {
      device: "A",
      action: "upsert",
      name: "Mock Feed",
      url_pattern: "/v1/feed",
      action_type: "map_local",
      mock_status: 200,
      mock_body: '{"ok":true}'
    });
    const ruleId = created.data.id;
    const toggled = await rw.callTool("manage_rewrite_rule", { device: "A", action: "toggle", id: ruleId });
    assert.equal(toggled.data.enabled, false);
    const deleted = await rw.callTool("manage_rewrite_rule", { device: "A", action: "delete", id: ruleId });
    assert.equal(deleted.data.ok, true);

    // manage_breakpoint resolve preserves original status/headers/body when omitted
    const resolved = await rw.callTool("manage_breakpoint", {
      device: "A",
      action: "resolve",
      id: 7,
      decision: "continue"
    });
    assert.equal(resolved.isError, false);
    assert.equal(phoneA.recorded.lastResolve.status, 200);
    assert.ok(phoneA.recorded.lastResolve.headers.some(([k]) => k === "x-keep"));
    assert.match(phoneA.recorded.lastResolve.body_text, /hidden/);

    // configure_network (upstream proxy + Hosts + ignore TLS + clear auto-bypass)
    const netRes = await rw.callTool("configure_network", {
      device: "A",
      upstream_proxy: { enabled: true, scheme: "socks5", host: "127.0.0.1", port: 1080, username: "u", password: "secret-proxy-pw" },
      host_mappings: [{ host: "*.dev.local", target: "127.0.0.1", port: 8443 }],
      ignore_upstream_tls_errors: true,
      clear_auto_bypass: true
    });
    assert.equal(netRes.isError, false);
    assert.equal(netRes.data.network_config.upstreamProxy.password, "[REDACTED]");
    assert.equal(netRes.data.auto_bypass_cleared.cleared, 1);

    // annotate_flow syncs marker & comment
    const annRes = await rw.callTool("annotate_flow", {
      device: "A",
      flow_id: 101,
      marked: true,
      comment: "login sample"
    });
    assert.equal(annRes.isError, false);
    const annDetail = await rw.callTool("get_flow_detail", { device: "A", flow_id: 101 });
    assert.equal(annDetail.data.marker, ":star:");
    assert.equal(annDetail.data.comment, "login sample");

    // manage_session save / list / rename / load / delete + import_har
    const savedSess = await rw.callTool("manage_session", { device: "A", action: "save", name: "QA Run", note: "v1" });
    assert.equal(savedSess.isError, false);
    const sessId = savedSess.data.session.id;
    const renamedSess = await rw.callTool("manage_session", { device: "A", action: "rename", session_id: sessId, name: "QA Run 2" });
    assert.equal(renamedSess.data.session.name, "QA Run 2");
    const loadedSess = await rw.callTool("manage_session", { device: "A", action: "load", session_id: sessId, replace: true });
    assert.equal(loadedSess.data.ok, true);
    const delSess = await rw.callTool("manage_session", { device: "A", action: "delete", session_id: sessId });
    assert.equal(delSess.data.ok, true);

    const harPath = join(exportDir, "escape-attempt.har");
    const importedHar = await rw.callTool("import_har", { device: "A", file_path: harPath, replace: true });
    assert.equal(importedHar.isError, false);
    assert.equal(importedHar.data.imported, 3);

    // clear_flows requires confirm: true
    const deniedClear = await rw.callTool("clear_flows", { device: "A", confirm: false });
    assert.equal(deniedClear.isError, true);
    const cleared = await rw.callTool("clear_flows", { device: "A", confirm: true });
    assert.equal(cleared.data.cleared, 2);

    assert.equal(rw.parseErrors.length, 0);
  } finally {
    await rw.close();
  }

  await phoneA.stop();
  await phoneB.stop();
  rmSync(dir, { recursive: true, force: true });
});

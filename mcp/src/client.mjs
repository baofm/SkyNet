import { normalizeAddress } from "./store.mjs";

export class SkyNetApiError extends Error {
  constructor(message, { status = 0, code = "API_ERROR", address = "", detail = null } = {}) {
    super(message);
    this.name = "SkyNetApiError";
    this.status = status;
    this.code = code;
    this.address = address;
    this.detail = detail;
  }
}

export class SkyNetClient {
  constructor(address, token = "", options = {}) {
    this.address = normalizeAddress(address);
    this.token = token || "";
    this.timeoutMs = Number(options.timeoutMs) > 0 ? Number(options.timeoutMs) : 12_000;
  }

  async request(method, path, { body, auth = true, expectText = false, timeoutMs } = {}) {
    const url = `${this.address}${path}`;
    const headers = {};
    if (auth) {
      if (!this.token) {
        throw new SkyNetApiError(
          `设备 ${this.address} 尚未持有会话令牌，请调用 pair_device 使用 6 位配对码连接。`,
          { status: 401, code: "UNAUTHORIZED", address: this.address }
        );
      }
      headers.Authorization = `Bearer ${this.token}`;
    } else if (this.token) {
      headers.Authorization = `Bearer ${this.token}`;
    }

    let payload;
    if (body !== undefined) {
      headers["Content-Type"] = "application/json; charset=utf-8";
      payload = typeof body === "string" ? body : JSON.stringify(body);
    }

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs ?? this.timeoutMs);

    let response;
    try {
      response = await fetch(url, {
        method,
        headers,
        body: payload,
        signal: controller.signal
      });
    } catch (err) {
      if (err?.name === "AbortError") {
        throw new SkyNetApiError(
          `请求设备 ${this.address} 超时（${timeoutMs ?? this.timeoutMs}ms）。请检查网络或确认手机桌面 Web 仍在运行。`,
          { status: 0, code: "TIMEOUT", address: this.address }
        );
      }
      throw new SkyNetApiError(
        `无法连接设备 ${this.address}（${err?.cause?.code || err?.message || "network error"}）。请确认手机与电脑在同一局域网且已开启「桌面 Web 控制台」，或使用 adb forward tcp:18082 tcp:18082 后连接 127.0.0.1:18082。`,
        { status: 0, code: "OFFLINE", address: this.address }
      );
    } finally {
      clearTimeout(timer);
    }

    const rawText = await response.text();
    let parsed = null;
    if (rawText && (!expectText || !response.ok)) {
      try {
        parsed = JSON.parse(rawText);
      } catch {
        parsed = null;
      }
    }

    if (!response.ok) {
      const serverMsg = parsed?.error || rawText.trim() || `HTTP ${response.status}`;
      if (response.status === 401) {
        throw new SkyNetApiError(
          `设备 ${this.address} 鉴权失败（${serverMsg}）。手机重启桌面 Web 后配对码和令牌会刷新，请调用 pair_device 重新配对。`,
          { status: 401, code: "UNAUTHORIZED", address: this.address, detail: serverMsg }
        );
      }
      throw new SkyNetApiError(`设备 ${this.address} 返回 HTTP ${response.status}: ${serverMsg}`, {
        status: response.status,
        code: `HTTP_${response.status}`,
        address: this.address,
        detail: parsed || rawText
      });
    }

    if (expectText) return rawText;
    return parsed ?? {};
  }

  getDevice() {
    return this.request("GET", "/remote-api/v1/device", { auth: false, timeoutMs: 4000 });
  }

  pair(code) {
    return this.request("POST", "/remote-api/v1/pair", {
      auth: false,
      body: { code: String(code ?? "").trim() }
    });
  }

  getCapture() {
    return this.request("GET", "/remote-api/v1/capture");
  }

  getNetworkConfig() {
    return this.request("GET", "/remote-api/v1/network");
  }

  updateNetworkConfig(payload) {
    return this.request("PUT", "/remote-api/v1/network", { body: payload });
  }

  getDiagnostics() {
    return this.request("GET", "/remote-api/v1/diagnostics", { timeoutMs: 8000 });
  }

  clearAutoBypass() {
    return this.request("DELETE", "/remote-api/v1/bypass/auto");
  }

  getAnnotations() {
    return this.request("GET", "/remote-api/v1/annotations");
  }

  setAnnotation(payload) {
    return this.request("PUT", "/remote-api/v1/annotations", { body: payload });
  }

  updateCapture(payload) {
    return this.request("PUT", "/remote-api/v1/capture", { body: payload });
  }

  startCapture(payload) {
    return this.request("POST", "/remote-api/v1/capture/start", { body: payload || {} });
  }

  stopCapture() {
    return this.request("POST", "/remote-api/v1/capture/stop", { body: {} });
  }

  filterFlows(filterRequest) {
    return this.request("POST", "/remote-api/v1/flows/filter", {
      body: filterRequest || {},
      timeoutMs: 15_000
    });
  }

  getFlowDetail(id, { decode = true } = {}) {
    const suffix = decode ? "?decode=true" : "";
    return this.request("GET", `/remote-api/v1/flows/${encodeURIComponent(id)}${suffix}`);
  }

  clearFlows() {
    return this.request("DELETE", "/remote-api/v1/flows");
  }

  removeFlows(refs) {
    return this.request("POST", "/remote-api/v1/flows/remove", { body: refs });
  }

  exportAllHar(redact = true) {
    return this.request("GET", `/remote-api/v1/flows/export/har?redact=${redact ? "true" : "false"}`, {
      expectText: true,
      timeoutMs: 30_000
    });
  }

  exportSelectedHar(refs, redact = true) {
    return this.request("POST", `/remote-api/v1/flows/export/har?redact=${redact ? "true" : "false"}`, {
      body: refs,
      expectText: true,
      timeoutMs: 30_000
    });
  }

  importHar(harText, { replace = false, saveAs = "" } = {}) {
    const qs = new URLSearchParams({ replace: replace ? "true" : "false" });
    if (saveAs) qs.set("save_as", saveAs);
    return this.request("POST", `/remote-api/v1/flows/import/har?${qs.toString()}`, {
      body: harText,
      timeoutMs: 30_000
    });
  }

  listSessions() {
    return this.request("GET", "/remote-api/v1/sessions");
  }

  saveSession(payload) {
    return this.request("POST", "/remote-api/v1/sessions/save", { body: payload || {} });
  }

  updateSession(id, payload) {
    return this.request("PUT", `/remote-api/v1/sessions/${encodeURIComponent(id)}`, { body: payload || {} });
  }

  loadSession(id, replace = true) {
    return this.request("POST", `/remote-api/v1/sessions/${encodeURIComponent(id)}/load`, {
      body: { replace: Boolean(replace) }
    });
  }

  deleteSession(id) {
    return this.request("DELETE", `/remote-api/v1/sessions/${encodeURIComponent(id)}`);
  }

  replay(payload) {
    return this.request("POST", "/remote-api/v1/replay", { body: payload, timeoutMs: 25_000 });
  }

  getRewriteRules() {
    return this.request("GET", "/remote-api/v1/rules/rewrite");
  }

  upsertRewriteRule(payload) {
    return this.request("POST", "/remote-api/v1/rules/rewrite", { body: payload });
  }

  toggleRewriteRule(id) {
    return this.request("POST", `/remote-api/v1/rules/rewrite/${encodeURIComponent(id)}/toggle`, { body: {} });
  }

  deleteRewriteRule(id) {
    return this.request("DELETE", `/remote-api/v1/rules/rewrite/${encodeURIComponent(id)}`);
  }

  getBreakpointRules() {
    return this.request("GET", "/remote-api/v1/breakpoints/rules");
  }

  upsertBreakpointRule(payload) {
    return this.request("POST", "/remote-api/v1/breakpoints/rules", { body: payload });
  }

  toggleBreakpointRule(id) {
    return this.request("POST", `/remote-api/v1/breakpoints/rules/${encodeURIComponent(id)}/toggle`, {
      body: {}
    });
  }

  deleteBreakpointRule(id) {
    return this.request("DELETE", `/remote-api/v1/breakpoints/rules/${encodeURIComponent(id)}`);
  }

  getPendingBreakpoints() {
    return this.request("GET", "/remote-api/v1/breakpoints/pending");
  }

  resolveBreakpoint(id, payload) {
    return this.request("POST", `/remote-api/v1/breakpoints/pending/${encodeURIComponent(id)}/resolve`, {
      body: payload
    });
  }

  listApps(includeSystem = false) {
    return this.request("GET", `/remote-api/v1/apps?include_system=${includeSystem ? "true" : "false"}`);
  }

  getFilterPresets() {
    return this.request("GET", "/remote-api/v1/filter-presets");
  }
}

export function clientFor(device, timeoutMs) {
  return new SkyNetClient(device.address, device.token, { timeoutMs });
}

import { readFileSync, writeFileSync, mkdirSync, renameSync, chmodSync } from "node:fs";
import { dirname, join } from "node:path";
import { homedir } from "node:os";

export const DEFAULT_PORT = 18082;
export const DEFAULT_CONFIG_DIR = join(homedir(), ".skynet");
export const DEFAULT_CONFIG_PATH = join(DEFAULT_CONFIG_DIR, "mcp-devices.json");
export const DEFAULT_EXPORT_DIR = join(DEFAULT_CONFIG_DIR, "exports");

/**
 * Normalize user-supplied host/URL into an origin string (e.g. "http://192.168.1.23:18082").
 */
export function normalizeAddress(input) {
  const raw = String(input ?? "").trim();
  if (!raw) throw new Error("设备地址不能为空");

  let candidate = raw;
  if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(candidate)) {
    candidate = `http://${candidate}`;
  }

  let parsed;
  try {
    parsed = new URL(candidate);
  } catch {
    throw new Error(`设备地址格式无效: ${raw}`);
  }

  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error(`仅支持 http/https 设备地址: ${raw}`);
  }
  if (!parsed.hostname) {
    throw new Error(`设备地址缺少主机名: ${raw}`);
  }
  if (!parsed.port && parsed.protocol === "http:") {
    parsed.port = String(DEFAULT_PORT);
  }
  return parsed.origin;
}

export class DeviceStore {
  constructor(options = {}) {
    this.configPath = options.configPath || DEFAULT_CONFIG_PATH;
    this.overrideDefault = options.defaultDevice || null;
    this.ephemeral = null;
    if (options.ephemeralUrl) {
      this.ephemeral = {
        deviceId: options.ephemeralId || "env-device",
        deviceName: options.ephemeralName || "Env Device",
        alias: options.ephemeralAlias || "env",
        address: normalizeAddress(options.ephemeralUrl),
        token: options.ephemeralToken || "",
        ephemeral: true
      };
    }
    this.data = this._load();
  }

  _load() {
    try {
      const text = readFileSync(this.configPath, "utf8");
      const parsed = JSON.parse(text);
      const devices = Array.isArray(parsed?.devices)
        ? parsed.devices
            .filter((d) => d && typeof d.deviceId === "string" && typeof d.address === "string")
            .map((d) => ({
              deviceId: d.deviceId,
              deviceName: String(d.deviceName || d.deviceId),
              alias: String(d.alias || "").trim(),
              address: normalizeAddress(d.address),
              token: String(d.token || ""),
              pairedAt: d.pairedAt || null,
              updatedAt: d.updatedAt || null
            }))
        : [];
      return {
        version: 1,
        defaultDeviceId: typeof parsed?.defaultDeviceId === "string" ? parsed.defaultDeviceId : null,
        devices
      };
    } catch {
      return { version: 1, defaultDeviceId: null, devices: [] };
    }
  }

  _save() {
    const dir = dirname(this.configPath);
    mkdirSync(dir, { recursive: true, mode: 0o700 });
    const tmp = `${this.configPath}.${process.pid}.${Date.now()}.tmp`;
    writeFileSync(tmp, JSON.stringify(this.data, null, 2) + "\n", { encoding: "utf8", mode: 0o600 });
    try {
      chmodSync(tmp, 0o600);
    } catch {
      // Ignore chmod failures on filesystems that do not support POSIX modes (e.g. Windows).
    }
    renameSync(tmp, this.configPath);
  }

  list() {
    const saved = this.data.devices.map((d) => ({ ...d, ephemeral: false }));
    if (this.ephemeral) {
      const exists = saved.some(
        (d) => d.deviceId === this.ephemeral.deviceId || d.address === this.ephemeral.address
      );
      if (!exists) return [{ ...this.ephemeral }, ...saved];
    }
    return saved;
  }

  getDefaultId() {
    if (this.overrideDefault) {
      const match = this._findOne(this.overrideDefault, false);
      if (match) return match.deviceId;
    }
    if (this.data.defaultDeviceId && this.list().some((d) => d.deviceId === this.data.defaultDeviceId)) {
      return this.data.defaultDeviceId;
    }
    const all = this.list();
    return all.length === 1 ? all[0].deviceId : null;
  }

  upsert(entry, { setDefault = false } = {}) {
    const address = normalizeAddress(entry.address);
    const now = new Date().toISOString();
    const idx = this.data.devices.findIndex(
      (d) => d.deviceId === entry.deviceId || (!entry.deviceId && d.address === address)
    );
    const existing = idx >= 0 ? this.data.devices[idx] : null;
    const record = {
      deviceId: entry.deviceId || existing?.deviceId || address,
      deviceName: String(entry.deviceName || existing?.deviceName || address).trim(),
      alias: entry.alias !== undefined ? String(entry.alias || "").trim() : existing?.alias || "",
      address,
      token: entry.token !== undefined ? String(entry.token || "") : existing?.token || "",
      pairedAt: entry.token ? now : existing?.pairedAt || null,
      updatedAt: now
    };
    if (idx >= 0) {
      this.data.devices[idx] = record;
    } else {
      this.data.devices.push(record);
    }
    if (setDefault || this.data.devices.length === 1) {
      this.data.defaultDeviceId = record.deviceId;
    }
    this._save();
    return { ...record, ephemeral: false };
  }

  remove(selector) {
    const target = this._findOne(selector, true);
    if (target.ephemeral) {
      throw new Error("该设备由环境变量提供，请通过取消 SKYNET_MCP_URL 移除");
    }
    this.data.devices = this.data.devices.filter((d) => d.deviceId !== target.deviceId);
    if (this.data.defaultDeviceId === target.deviceId) {
      this.data.defaultDeviceId = this.data.devices[0]?.deviceId || null;
    }
    this._save();
    return target;
  }

  setDefault(selector) {
    const target = this._findOne(selector, true);
    this.data.defaultDeviceId = target.deviceId;
    this._save();
    return target;
  }

  _findOne(selector, throwOnError) {
    const query = String(selector ?? "").trim();
    const all = this.list();
    if (!query) {
      if (throwOnError) throw new Error("请指定设备 ID、别名或名称");
      return null;
    }
    const lower = query.toLowerCase();
    const exact = all.filter(
      (d) =>
        d.deviceId.toLowerCase() === lower ||
        (d.alias && d.alias.toLowerCase() === lower) ||
        d.deviceName.toLowerCase() === lower ||
        d.address.toLowerCase() === lower
    );
    if (exact.length === 1) return exact[0];
    if (exact.length > 1) {
      if (throwOnError) {
        const names = exact.map((d) => `${displayName(d)} (${d.deviceId})`).join(", ");
        throw new Error(`设备名 "${query}" 存在多个匹配: ${names}，请改用 deviceId`);
      }
      return null;
    }
    const prefix = all.filter((d) => d.deviceId.toLowerCase().startsWith(lower));
    if (prefix.length === 1) return prefix[0];

    if (throwOnError) {
      const available = all.length
        ? all.map((d) => `${displayName(d)} (${d.deviceId})`).join(", ")
        : "无（请先调用 pair_device 配对）";
      throw new Error(`未找到设备 "${query}"。当前已保存设备: ${available}`);
    }
    return null;
  }

  /**
   * Resolve a single target device.
   */
  resolveSingle(selector) {
    if (selector !== undefined && selector !== null && String(selector).trim() !== "") {
      if (String(selector).trim().toLowerCase() === "all") {
        throw new Error('该操作不支持 "all"，请指定具体一台设备');
      }
      return this._findOne(selector, true);
    }
    const all = this.list();
    if (all.length === 0) {
      throw new Error("尚未配对任何 SkyNet 设备。请先在手机开启「桌面 Web 控制台」并调用 pair_device(host, code)。");
    }
    if (all.length === 1) return all[0];
    const defaultId = this.getDefaultId();
    if (defaultId) {
      const found = all.find((d) => d.deviceId === defaultId);
      if (found) return found;
    }
    const names = all.map((d) => `${displayName(d)} (${d.deviceId})`).join(", ");
    throw new Error(`当前已保存多台设备，请通过 device 参数指定目标: ${names}`);
  }

  /**
   * Resolve one or all target devices (for read-only multi-device tools).
   */
  resolveMany(selector) {
    const all = this.list();
    if (all.length === 0) {
      throw new Error("尚未配对任何 SkyNet 设备。请先在手机开启「桌面 Web 控制台」并调用 pair_device(host, code)。");
    }
    const trimmed = String(selector ?? "").trim();
    if (!trimmed || trimmed.toLowerCase() === "all") {
      if (!trimmed && this.overrideDefault) {
        const match = this._findOne(this.overrideDefault, false);
        if (match) return [match];
      }
      return all;
    }
    return [this._findOne(trimmed, true)];
  }
}

export function displayName(device) {
  return (device?.alias && device.alias.trim()) || device?.deviceName || device?.deviceId || "unknown";
}

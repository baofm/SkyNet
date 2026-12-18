import { createInterface } from "node:readline";

export const SUPPORTED_PROTOCOL_VERSIONS = [
  "2025-11-25",
  "2025-06-18",
  "2025-03-26",
  "2024-11-05"
];

export const JSONRPC_ERRORS = {
  PARSE_ERROR: -32700,
  INVALID_REQUEST: -32600,
  METHOD_NOT_FOUND: -32601,
  INVALID_PARAMS: -32602,
  INTERNAL_ERROR: -32603
};

/**
 * Minimal, spec-compliant MCP JSON-RPC 2.0 server independent of transport.
 */
export class McpServer {
  constructor({ name, version, instructions = "" }) {
    this.serverInfo = { name, version };
    this.instructions = instructions;
    this.tools = new Map();
    this.resources = new Map();
    this.prompts = new Map();
    this.initialized = false;
  }

  registerTool(definition, handler) {
    this.tools.set(definition.name, { definition, handler });
  }

  registerResource(definition, reader) {
    this.resources.set(definition.uri, { definition, reader });
  }

  registerPrompt(definition, renderer) {
    this.prompts.set(definition.name, { definition, renderer });
  }

  async handleMessage(message) {
    if (!message || typeof message !== "object" || Array.isArray(message)) {
      return makeError(null, JSONRPC_ERRORS.INVALID_REQUEST, "Invalid JSON-RPC request");
    }
    const hasId = Object.prototype.hasOwnProperty.call(message, "id");
    const id = hasId ? message.id : null;
    const { jsonrpc, method, params } = message;

    if (jsonrpc !== "2.0" || typeof method !== "string") {
      return hasId ? makeError(id, JSONRPC_ERRORS.INVALID_REQUEST, "Invalid JSON-RPC 2.0 message") : null;
    }

    // Notifications do not expect a response.
    if (!hasId) {
      if (method === "notifications/initialized") {
        this.initialized = true;
      }
      return null;
    }

    try {
      const result = await this._dispatch(method, params || {});
      return { jsonrpc: "2.0", id, result };
    } catch (err) {
      if (err && typeof err.rpcCode === "number") {
        return makeError(id, err.rpcCode, err.message, err.data);
      }
      return makeError(id, JSONRPC_ERRORS.INTERNAL_ERROR, err?.message || "Internal server error");
    }
  }

  async _dispatch(method, params) {
    switch (method) {
      case "initialize": {
        const requested = typeof params.protocolVersion === "string" ? params.protocolVersion : "";
        const protocolVersion = SUPPORTED_PROTOCOL_VERSIONS.includes(requested)
          ? requested
          : SUPPORTED_PROTOCOL_VERSIONS[0];
        const result = {
          protocolVersion,
          capabilities: {
            tools: {},
            resources: {},
            prompts: {}
          },
          serverInfo: this.serverInfo
        };
        if (this.instructions) result.instructions = this.instructions;
        return result;
      }

      case "ping":
        return {};

      case "tools/list":
        return {
          tools: Array.from(this.tools.values(), ({ definition }) => definition)
        };

      case "tools/call": {
        const name = params?.name;
        if (typeof name !== "string" || !this.tools.has(name)) {
          throw rpcError(JSONRPC_ERRORS.INVALID_PARAMS, `Unknown tool: ${String(name)}`);
        }
        const args = params?.arguments && typeof params.arguments === "object" ? params.arguments : {};
        const { handler } = this.tools.get(name);
        try {
          const payload = await handler(args);
          const text = typeof payload === "string" ? payload : JSON.stringify(payload);
          return { content: [{ type: "text", text }] };
        } catch (err) {
          const text = JSON.stringify({
            error: err?.message || String(err),
            ...(err?.code ? { code: err.code } : {})
          });
          return { content: [{ type: "text", text }], isError: true };
        }
      }

      case "resources/list":
        return {
          resources: Array.from(this.resources.values(), ({ definition }) => definition)
        };

      case "resources/templates/list":
        return { resourceTemplates: [] };

      case "resources/read": {
        const uri = params?.uri;
        if (typeof uri !== "string" || !this.resources.has(uri)) {
          throw rpcError(JSONRPC_ERRORS.INVALID_PARAMS, `Unknown resource: ${String(uri)}`);
        }
        const { definition, reader } = this.resources.get(uri);
        const text = await reader();
        return {
          contents: [
            {
              uri: definition.uri,
              mimeType: definition.mimeType || "text/plain; charset=utf-8",
              text: typeof text === "string" ? text : JSON.stringify(text, null, 2)
            }
          ]
        };
      }

      case "prompts/list":
        return {
          prompts: Array.from(this.prompts.values(), ({ definition }) => definition)
        };

      case "prompts/get": {
        const name = params?.name;
        if (typeof name !== "string" || !this.prompts.has(name)) {
          throw rpcError(JSONRPC_ERRORS.INVALID_PARAMS, `Unknown prompt: ${String(name)}`);
        }
        const args = params?.arguments && typeof params.arguments === "object" ? params.arguments : {};
        const { definition, renderer } = this.prompts.get(name);
        const messages = await renderer(args);
        return {
          description: definition.description,
          messages
        };
      }

      default:
        throw rpcError(JSONRPC_ERRORS.METHOD_NOT_FOUND, `Method not found: ${method}`);
    }
  }
}

export function rpcError(rpcCode, message, data) {
  const err = new Error(message);
  err.rpcCode = rpcCode;
  if (data !== undefined) err.data = data;
  return err;
}

function makeError(id, code, message, data) {
  const error = { code, message };
  if (data !== undefined) error.data = data;
  return { jsonrpc: "2.0", id, error };
}

/**
 * Connect an McpServer to newline-delimited stdio streams.
 * All diagnostics are written to stderr; stdout is reserved strictly for JSON-RPC frames.
 */
export function startStdioTransport(server, { input = process.stdin, output = process.stdout } = {}) {
  const rl = createInterface({ input, crlfDelay: Infinity });
  const write = (obj) => {
    if (!output.writableEnded) {
      output.write(JSON.stringify(obj) + "\n");
    }
  };

  rl.on("line", (line) => {
    const trimmed = line.trim();
    if (!trimmed) return;
    let message;
    try {
      message = JSON.parse(trimmed);
    } catch (err) {
      write(makeError(null, JSONRPC_ERRORS.PARSE_ERROR, `Parse error: ${err.message}`));
      return;
    }
    Promise.resolve(server.handleMessage(message))
      .then((response) => {
        if (response) write(response);
      })
      .catch((err) => {
        const id = message && Object.prototype.hasOwnProperty.call(message, "id") ? message.id : null;
        if (id !== null) write(makeError(id, JSONRPC_ERRORS.INTERNAL_ERROR, err?.message || "Internal error"));
      });
  });

  return rl;
}

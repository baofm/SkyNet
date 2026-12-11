# SkyNet Daemon <-> Android App IPC API Contract (v1.0)

- **Base URL**: `http://127.0.0.1:18081` (bound strictly to loopback `127.0.0.1`)
- **Proxy Port**: `127.0.0.1:18080` (configurable via CLI `--proxy-port`)
- **Data Directory**: `--data-dir <path>` (default `/data/local/tmp/skynet` or app files dir)
- **Content-Type**: `application/json; charset=utf-8`

## 1. Health & Status
`GET /api/health`

Response `200 OK`:
```json
{
  "status": "ok",
  "version": "0.1.0",
  "capturing": false,
  "proxy_port": 18080,
  "api_port": 18081,
  "flow_count": 0,
  "mode": "whitelist",
  "target_uids": []
}
```

## 2. Capture Control
`POST /api/capture/start`

Request:
```json
{
  "mode": "whitelist",
  "target_uids": [10234, 10256],
  "bypass_hosts": ["*.icbc.com.cn", "*.alipay.com"],
  "block_quic": true
}
```
- `mode`: `"whitelist"` | `"blacklist"` | `"all"`
- Daemon enables capture and (when running with root & `--manage-iptables`) sets up `SKYNET_OUTPUT` iptables NAT REDIRECT rules to `proxy_port`.

Response `200 OK`:
```json
{
  "ok": true,
  "capturing": true,
  "iptables_applied": true,
  "message": "Capture started"
}
```

`POST /api/capture/stop`

Response `200 OK`:
```json
{
  "ok": true,
  "capturing": false,
  "iptables_cleaned": true,
  "message": "Capture stopped"
}
```

## 3. Flows List & Search
`GET /api/flows?since_id=0&limit=100&q=&method=&status_group=&uid=&body_q=&req_body_q=&res_body_q=&header_q=&req_header_q=&res_header_q=`

Query params (all optional):
- `since_id`: integer (return flows with `id > since_id`, ordered by `id DESC` or `ASC` - default newest first when `since_id=0`, or ascending when `since_id > 0`)
- `limit`: integer (default `200`, max `1000`)
- `q`: substring filter matching `url`, `host`, or `path` (case-insensitive)
- `method`: e.g. `GET`, `POST`
- `status_group`: `2xx`, `3xx`, `4xx`, `5xx`, `err`
- `uid`: integer UID filter
- `body_q`: substring filter matching `req_body_text`, `res_body_text`, or WebSocket `ws_frames[].payload_text` (case-insensitive)
- `req_body_q`: substring filter matching `req_body_text` only
- `res_body_q`: substring filter matching `res_body_text` only
- `header_q`: substring filter matching `req_headers` or `res_headers` (key, value, or `key: value`)
- `req_header_q`: substring filter matching `req_headers` only
- `res_header_q`: substring filter matching `res_headers` only

Response `200 OK`:
```json
{
  "flows": [
    {
      "id": 1,
      "uid": 10234,
      "method": "GET",
      "scheme": "https",
      "host": "api.example.com",
      "port": 443,
      "path": "/v1/users?page=1",
      "url": "https://api.example.com/v1/users?page=1",
      "protocol": "HTTP/1.1",
      "status": 200,
      "content_type": "application/json",
      "req_size": 128,
      "res_size": 2048,
      "duration_ms": 84,
      "timestamp_ms": 1733754800000,
      "error": null
    }
  ],
  "total": 1
}
```

## 4. Flow Detail
`GET /api/flows/{id}`

Response `200 OK`:
```json
{
  "id": 1,
  "uid": 10234,
  "method": "POST",
  "scheme": "https",
  "host": "api.example.com",
  "port": 443,
  "path": "/v1/items",
  "url": "https://api.example.com/v1/items",
  "protocol": "HTTP/1.1",
  "status": 200,
  "content_type": "application/json",
  "req_size": 45,
  "res_size": 120,
  "duration_ms": 62,
  "timestamp_ms": 1733754800000,
  "remote_addr": "93.184.216.34:443",
  "req_headers": [["host", "api.example.com"], ["content-type", "application/json"]],
  "res_headers": [["content-type", "application/json"]],
  "req_body_base64": "eyJuYW1lIjoidGVzdCJ9",
  "res_body_base64": "eyJvayI6dHJ1ZX0=",
  "req_body_text": "{\"name\":\"test\"}",
  "res_body_text": "{\"ok\":true}",
  "req_is_binary": false,
  "res_is_binary": false,
  "req_text_truncated": false,
  "res_text_truncated": false,
  "error": null
}
```

The daemon stores up to 1 MiB of wire bytes per body in the Base64 fields. The text fields contain up to 1 MiB after decompression, ending on a complete UTF-8 character. The corresponding `*_text_truncated` flag indicates that additional decoded text was omitted.

## 5. Clear Flows
`DELETE /api/flows`

Response `200 OK`:
```json
{ "ok": true, "cleared": 42 }
```

## 6. Export HAR 1.2
`GET /api/flows/export/har`

Response `200 OK`: Standard HAR 1.2 JSON (`{ "log": { "version": "1.2", "creator": { "name": "SkyNet", "version": "0.1.0" }, "entries": [...] } }`).

## 7. CA Certificate Management
`GET /api/ca/info`

Response `200 OK`:
```json
{
  "exists": true,
  "cert_path": "/data/local/tmp/skynet/ca/skynet_ca.crt",
  "subject_hash_name": "a1b2c3d4.0",
  "sha256_fingerprint": "AA:BB:CC:...",
  "subject": "CN=SkyNet Local Debug CA, O=SkyNet",
  "not_before": "2026-01-01T00:00:00Z",
  "not_after": "2036-01-01T00:00:00Z"
}
```

`POST /api/ca/regenerate`

Response `200 OK`: Same schema as `GET /api/ca/info`.

## 8. Replay Request
`POST /api/replay`

Request:
```json
{
  "method": "POST",
  "url": "https://api.example.com/v1/items",
  "headers": [["content-type", "application/json"]],
  "body_base64": "eyJuYW1lIjoidGVzdCJ9"
}
```

Response `200 OK`:
```json
{
  "ok": true,
  "status": 200,
  "duration_ms": 55,
  "res_headers": [["content-type", "application/json"]],
  "res_body_text": "{\"ok\":true}",
  "res_body_base64": "eyJvayI6dHJ1ZX0=",
  "error": null
}
```


---

## v1.1 Extensions (Custom Ports, Rewrite/Map Local, Breakpoint, WebSocket)

### 9. Extended Health & Capture Start (Backward Compatible)

`GET /api/health` adds:
```json
{
  "port_mode": "standard",
  "custom_ports": [80, 443, 8080, 8443],
  "pending_breakpoints": 0
}
```

`POST /api/capture/start` accepts optional fields (and supports hot-reloading rules while already capturing without clearing flows):
```json
{
  "mode": "whitelist",
  "target_uids": [10264],
  "bypass_hosts": [],
  "block_quic": true,
  "port_mode": "standard",
  "custom_ports": [80, 443, 8080, 8443]
}
```
- `port_mode`: `"standard"` (80 & 443) | `"custom"` (ports in `custom_ports`) | `"all"` (all TCP ports 1-65535)

### 10. Extended Flow Summary & Flow Detail (WebSocket & Rule Tags)

`FlowSummary` adds optional fields:
```json
{
  "rewritten": false,
  "matched_rule": null,
  "ws_frame_count": 0
}
```

`FlowDetail` adds:
```json
{
  "rewritten": false,
  "matched_rule": null,
  "ws_frames": [
    {
      "id": 1,
      "direction": "send",
      "opcode": "text",
      "payload_text": "{\"type\":\"ping\"}",
      "size": 15,
      "timestamp_ms": 1733754801000
    }
  ]
}
```

### 11. Rewrite & Map Local Rules
`GET /api/rules/rewrite` -> `{ "rules": [ RewriteRule ] }`

`POST /api/rules/rewrite` -> creates/updates a rule and returns the created `RewriteRule`:
```json
{
  "name": "Mock Weather",
  "enabled": true,
  "url_pattern": "weatherapi.market.xiaomi.com/wtr-v3/ip",
  "method": "",
  "action_type": "map_local",
  "add_req_headers": [],
  "add_res_headers": [["X-SkyNet-Mock", "true"]],
  "mock_status": 200,
  "mock_content_type": "application/json",
  "mock_body": "{\"mock\":true}"
}
```
- `action_type`: `"rewrite_headers"` | `"map_local"`
- `method`: `""` (any) or `"GET"`, `"POST"`, etc.

`POST /api/rules/rewrite/{id}/toggle` -> toggles `enabled`, returns updated `RewriteRule`.

`DELETE /api/rules/rewrite/{id}` -> `{ "ok": true }`.

### 12. Breakpoint Rules & Live Resolution
`GET /api/breakpoints/rules` -> `{ "rules": [ BreakpointRule ] }`

`POST /api/breakpoints/rules`:
```json
{
  "name": "Pause Login",
  "enabled": true,
  "url_pattern": "/api/login",
  "method": "POST",
  "phase": "request"
}
```
- `phase`: `"request"` | `"response"` | `"both"`

`POST /api/breakpoints/rules/{id}/toggle` -> toggles `enabled`, returns updated `BreakpointRule`.

`DELETE /api/breakpoints/rules/{id}` -> `{ "ok": true }`.

`GET /api/breakpoints/pending` -> `{ "pending": [ PendingBreakpoint ] }`
```json
{
  "pending": [
    {
      "id": 1,
      "phase": "request",
      "method": "POST",
      "url": "https://api.example.com/v1/test",
      "status": 0,
      "headers": [["content-type", "application/json"]],
      "body_text": "{\"a\":1}",
      "created_at_ms": 1733754800000
    }
  ]
}
```

`POST /api/breakpoints/pending/{id}/resolve`:
```json
{
  "action": "continue",
  "status": 200,
  "headers": [["content-type", "application/json"]],
  "body_text": "{\"a\":2}"
}
```
- `action`: `"continue"` | `"abort"`
- Timeout fail-safe: Daemon auto-continues any unresolved breakpoint after 60 seconds so target apps never deadlock.

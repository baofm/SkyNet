export const FILTER_SYNTAX_MARKDOWN = `# SkyNet FlowFilterEngine 过滤语法速查

\`search_flows\` 的 \`query\` 字段直接复用手机端 \`FlowFilterEngine\`（mitmproxy 风格表达式 + 扩展语法）。

## 常用谓词

| 语法 | 说明 | 示例 |
| :--- | :--- | :--- |
| \`~d <域名>\` | 域名正则；通配符可用 \`host:*.example.org\` | \`~d api\\.example\\.com\` |
| \`~u <地址>\` | 匹配完整 URL | \`~u /v1/users\` |
| \`~m <方法>\` | 匹配 HTTP 方法 | \`~m POST\` |
| \`~c <状态码>\` | 单值、分组或区间 | \`(~c 4xx \\| ~c 5xx)\` |
| \`~e\` | 记录到错误 | \`~e\` |
| \`~q\` / \`~s\` | 尚无响应 / 已有响应 | \`~q\` |
| \`!~a\` | 隐藏图片、JS、CSS 和字体等静态资源 | \`!~a\` |
| \`~t\` / \`~tq\` / \`~ts\` | 全部 / 请求 / 响应 Content-Type | \`~ts json\` |
| \`~b\` / \`~bq\` / \`~bs\` | 全部正文 / 请求体 / 响应体（含对应方向 WS 帧） | \`~bs "code":500\` |
| \`~h\` / \`~hq\` / \`~hs\` | 全部标头 / 请求头 / 响应头 | \`~hq "^content-type: .*json"\` |
| \`~http\` / \`~websocket\` | HTTP 请求 / WebSocket 会话 | \`~websocket\` |
| \`~dst <地址>\` | 目标主机和端口 | \`~dst :443$\` |
| \`~meta <内容>\` | 本地元数据（如 \`uid\`、\`rewritten\`） | \`~meta "^uid: 10234"\` |
| \`~rw\` | 命中重写规则 | \`~rw\` |
| \`~dur >500\` | 按耗时过滤（\`>\` \`>=\` \`<\` \`<=\`，单位 ms） | \`~dur >=1000\` |
| \`~size >50k\` | 按响应大小过滤（支持 \`b\`/\`k\`/\`m\`） | \`~size >100k\` |
| \`~app <名称>\` | 按应用名 / 包名 / UID 过滤 | \`~app com.example\` |
| \`-关键词\` | 快速排除（搜索风格） | \`-log -metrics\` |

## 组合逻辑

- 空格或 \`&\` 表示 **且（AND）**
- \`|\` 表示 **或（OR）**
- \`!\` 表示 **非（NOT）**
- 支持括号 \`()\` 分组

示例：\`(~m POST | ~m PUT) & !~a & ~d api & (~c 4xx | ~c 5xx | ~dur >1000)\`

## 结构化过滤参数（\`search_flows\`）

除了 \`query\`，还可以直接传：
- \`hide_assets\`（布尔）
- \`only_rewritten\`（布尔）
- \`methods\`（如 \`["POST","PUT"]\`）
- \`status_groups\`（\`"2xx"\` | \`"3xx"\` | \`"4xx"\` | \`"5xx"\` | \`"err"\`）
- \`content_categories\`（\`"JSON"\` | \`"HTML_XML"\` | \`"JS_CSS"\` | \`"IMAGE"\` | \`"MEDIA"\` | \`"TEXT"\` | \`"BINARY"\` | \`"WS"\`）
- \`protocol\`（\`"ALL"\` | \`"HTTPS"\` | \`"HTTP"\` | \`"WS"\`）
- \`min_duration_ms\` / \`min_response_bytes\`
- \`focus_hosts\` / \`exclude_hosts\`（支持通配符）
- \`app\`（按应用名/包名或 UID，由 \`~app\` 或 \`selected_app_uids\` 过滤）
- \`body_query\` / \`req_body_query\` / \`res_body_query\` / \`header_query\`
- \`since_minutes\` / \`since_timestamp_ms\` / \`since_id\`
- \`limit\`（默认 30，最大 200）/ \`offset\`
`;

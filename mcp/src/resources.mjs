import { FILTER_SYNTAX_MARKDOWN } from "./syntax.mjs";
import { displayName } from "./store.mjs";

export function registerResourcesAndPrompts(server, { store }) {
  server.registerResource(
    {
      uri: "skynet://filter-syntax",
      name: "SkyNet Filter Syntax",
      description: "SkyNet FlowFilterEngine 过滤表达式语法与 search_flows 参数速查",
      mimeType: "text/markdown; charset=utf-8"
    },
    () => FILTER_SYNTAX_MARKDOWN
  );

  server.registerResource(
    {
      uri: "skynet://devices",
      name: "Saved SkyNet Devices",
      description: "本地已保存的 SkyNet 设备清单（不含敏感令牌）",
      mimeType: "application/json; charset=utf-8"
    },
    () => {
      const defaultId = store.getDefaultId();
      return {
        config_path: store.configPath,
        devices: store.list().map((d) => ({
          device_id: d.deviceId,
          device_name: d.deviceName,
          alias: d.alias || "",
          display_name: displayName(d),
          address: d.address,
          is_default: d.deviceId === defaultId,
          has_token: Boolean(d.token)
        }))
      };
    }
  );

  server.registerPrompt(
    {
      name: "diagnose-failures",
      description: "排查 SkyNet 抓包中的失败请求（4xx/5xx/err）与慢接口，给出根因假设与复现建议。",
      arguments: [
        { name: "device", description: "可选：目标设备 ID/别名（默认聚合全部）", required: false },
        { name: "app", description: "可选：限定应用名或包名", required: false },
        { name: "since_minutes", description: "可选：仅看最近 N 分钟", required: false }
      ]
    },
    (args) => {
      const scope = [
        args.device ? `设备=${args.device}` : "全部已配对设备",
        args.app ? `应用=${args.app}` : null,
        args.since_minutes ? `最近 ${args.since_minutes} 分钟` : null
      ]
        .filter(Boolean)
        .join("，");
      return [
        {
          role: "user",
          content: {
            type: "text",
            text:
              `请使用 SkyNet MCP 工具排查（${scope}）中的异常与慢接口：\n` +
              `1. 先调用 summarize_traffic 获取状态码分布、Top Host、最近失败样本与慢请求（建议 hide_assets=true）。\n` +
              `2. 如需更多记录，再调用 search_flows 按 status_groups=["4xx","5xx","err"] 或 min_duration_ms 分页筛选。\n` +
              `3. 仅针对最具代表性的 2-5 条异常请求调用 get_flow_detail（先看 response/headers，必要时用 body_grep 或 json_path 节省上下文）。\n` +
              `4. 输出：问题概览、按接口归类的报错/超时原因、疑似客户端还是服务端问题、以及下一步排查或修复建议（不要要求泄露已脱敏的凭据）。`
          }
        }
      ];
    }
  );

  server.registerPrompt(
    {
      name: "generate-api-spec",
      description: "基于筛选出的抓包流量整理接口文档、请求示例（cURL）与类型定义。",
      arguments: [
        { name: "query", description: "必填：筛选目标接口的 FlowFilterEngine 表达式或关键词", required: true },
        { name: "format", description: "可选：typescript / kotlin / openapi / markdown（默认 markdown）", required: false }
      ]
    },
    (args) => [
      {
        role: "user",
        content: {
          type: "text",
          text:
            `请根据 SkyNet 抓包记录生成接口文档（目标格式：${args.format || "markdown"}）：\n` +
            `1. 调用 search_flows(query=${JSON.stringify(args.query || "")}, hide_assets=true, limit=30) 找到相关请求。\n` +
            `2. 对每个唯一接口（method + path）抽取 1-2 条成功和失败样本，调用 get_flow_detail 查看脱敏后的请求/响应结构。\n` +
            `3. 总结：端点、方法、关键 Header、Query/Body 字段与类型、响应结构与错误码示例、以及脱敏后的 cURL 命令。`
        }
      }
    ]
  );

  server.registerPrompt(
    {
      name: "compare-devices",
      description: "对比两台已配对手机上同一接口的请求与响应差异（用于排查机型、账号或灰度差异）。",
      arguments: [
        { name: "query", description: "必填：目标接口关键词或路径（如 /v1/feed）", required: true },
        { name: "left_device", description: "可选：设备 A 名称/别名", required: false },
        { name: "right_device", description: "可选：设备 B 名称/别名", required: false }
      ]
    },
    (args) => [
      {
        role: "user",
        content: {
          type: "text",
          text:
            `请对比两台手机上的接口 ${JSON.stringify(args.query || "")}：\n` +
            `1. 先调用 list_devices 确认在线设备（参考：${args.left_device || "设备 A"} vs ${args.right_device || "设备 B"}）。\n` +
            `2. 在 search_flows 中按 query=${JSON.stringify(args.query || "")} 找到两台设备各自最近的一条记录。\n` +
            `3. 调用 diff_flows 对比两条记录的 Query、Header 与 JSON/文本正文差异。\n` +
            `4. 重点指出可能导致行为不同的字段差异，并忽略正常的时间/追踪差异。`
        }
      }
    ]
  );
}

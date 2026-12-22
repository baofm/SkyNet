# Protobuf 参数名预览

SkyNet 使用导入的 `.proto` 解析字段名和类型，支持任意应用的接口。协议文件在设备本地加载和保存。

## 导入协议

1. 打开 **工具与设置 → Protobuf 协议 → 导入 .proto / ZIP**。
2. 可多选独立的 `.proto`。如果协议包含 `import`，建议打包成 ZIP，并保留依赖的相对目录，例如：

   ```text
   api/search.proto
   shared/pagination.proto
   ```

   `search.proto` 中的 `import "shared/pagination.proto";` 必须能在 ZIP 中找到对应文件。Google 标准协议（例如 `google/protobuf/timestamp.proto`）可直接引用。
3. 导入成功后，重新查看已有抓包的 Request、Response，无须重新抓包。

新导入会合并到已有协议；相同路径的文件会被替换。语法错误、类型冲突或缺少依赖时，导入会显示错误并保留之前有效的协议。可以用“清除协议”删除已导入的全部定义和手动选择记录。

## 自动匹配和手动选择

gRPC 根据完整的 `/包名.Service/Method` 匹配 `service` 的 `rpc` 声明，并分别使用请求类型和响应类型：

```proto
syntax = "proto3";
package example.search.v1;

service Search {
  rpc Find (FindRequest) returns (FindReply);
}
message FindRequest { string keyword = 1; }
message FindReply { repeated string results = 1; }
```

对于 `/example.search.v1.Search/Find`，Request 显示 `keyword`，Response 显示 `results`。同名方法出现在其他包或服务中时会独立匹配。

如果 `.proto` 只有消息定义，或者接口使用普通 HTTP Protobuf，可在详情正文下方点击 **选择消息类型**，搜索完整消息名。选择按主机、接口路径及请求/响应方向分别保存。“自动匹配”可以清除当前方向的手动选择。普通 Protobuf 支持 `application/protobuf`、`application/x-protobuf`、`application/vnd.google.protobuf`；其他二进制正文可以手动选择类型。

## 显示规则

- 使用 `.proto` 声明的原始字段名（例如 `page_size`），支持嵌套消息、repeated、packed、map、枚举和 oneof。
- repeated 始终显示数组，map 显示对象；枚举显示声明的名称，未定义的枚举值保留数字。
- bytes 显示 Base64；超过 JSON 安全整数范围的数值显示字符串，避免丢失精度。
- 没有出现在正文中的字段不会补造默认值。
- 未被协议定义的字段或与声明 wire type 不一致的字段保留在 `@unknown` 中，键为 `field_编号`。未知字段内部的嵌套结构仍是推断结果。
- 没有匹配协议时继续提供字段编号预览，并提示导入或选择消息类型。仅凭 Protobuf 正文无法恢复原始字段名；旧版协议未定义的字段需要更新协议后才能显示名称。
- JSON 预览仍支持解开字符串中的编码 JSON 和 URL 查询参数；Hex 始终显示抓包保存的原始字节。

## 资源限制与验证

协议最多 512 个文件，单文件最多 2 MiB，总计最多 8 MiB。ZIP 最多 2048 个条目，解压读取量最多 16 MiB；所有条目都会检查路径，禁止绝对路径和路径穿越。

解析和格式化在后台进行，协议编译后缓存。gRPC 帧输入最多读取 2 MiB、解压后最多 1 MiB；普通 Protobuf 正文最多读取 1 MiB。预览最多处理 128 个 gRPC 帧、16384 个字段/packed 元素，嵌套深度最多 12 层；超过上限会显示提示。分页沿用每页 16 KiB，原始抓包不会被改写。

`ProtobufSchemaTest` 覆盖不同服务的同名接口、请求/响应分离、import、Google 标准类型、手动消息类型、常用字段类型、未知/不匹配字段、ZIP 路径检查和预览上限。

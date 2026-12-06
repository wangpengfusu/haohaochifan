# 百炼固定渠道改造 · 2026-12-05

## 使用

Android 和网页端的食物分析、目标计算、AI 教练固定调用北京地域的阿里云百炼。设置 → 百炼 AI 中填写北京地域的百炼 API Key；默认模型为 `qwen3.7-plus`，可选 `qwen4-max`、`qwen3-vl-plus`。没有渠道、配置组或备用渠道选择。语音识别仍由独立的语音设置管理。

固定 API 地址：`https://dashscope.aliyuncs.com/compatible-mode/v1`。这是百炼仍支持的北京兼容域名；无需让用户额外配置 Workspace ID。使用按量付费 Key，不使用 Coding Plan 或 Token Plan 的专用 Key。请求显式关闭思考，保留图片、流式文本和 Function Calling。

## 已有数据迁移

- Android 使用独立、固定的百炼配置 ID。启动时只迁移原来已指向北京兼容域名的百炼凭证；其他提供商密钥不会被重新解释为百炼密钥。启动迁移尚未结束时，读取配置也只会返回固定百炼配置。
- Android 再次启动保留已填百炼密钥和所选模型。历史枚举保留用于解析旧存储；运行配置、设置和首次引导均不再提供渠道切换。
- 网页端使用独立的 `provider:bailian` 加密存储项。旧渠道密钥不参与选择和请求，需在百炼设置中重新填写。已保存的旧渠道偏好与备用开关不会重新生效。
- 饮食、身体指标、聊天记录和导入导出格式不变。写入建议仍由用户确认。

## 验证

- 网页 TypeScript 检查通过。
- 网页原业务回归与百炼专项测试共 563 项通过；另外新增的旧密钥隔离测试 1 项通过。
- 百炼专项覆盖固定域名、旧模型回归默认值、关闭思考、图片序列化、工具参数与结果回传、usage 尾块、截断和断流、HTTP 429 不切渠道。
- Android 编译、APK 构建及两项 Robolectric 迁移测试通过（BailianMigrationTest，2 tests / 0 failures / 0 errors）。测试覆盖升级前读取隔离、旧渠道凭证不迁移、固定地址、禁止备用、已有北京百炼密钥迁移与重复启动保留。
- 未提供真实百炼 Key，因此没有真实模型、账单、限流、识别质量或浏览器跨域实测。连接测试目前验证鉴权与模型列表，不等同于每个模型的推理权限验证。
- 界面自动检查的浏览器工具连接失败（native pipe closed），不声称完成真机/浏览器界面验收。

改动前文件副本与检查日志：工作区 `work/bailian-migration/`。

## 交付

最终安装包：`chompass-local/apk/Chompass-6.3.1-bailian-universal-debug.apk`（工作区相对路径，debug 构建）。最终源码重新构建成功，APK ZIP 完整性检查通过。未自动安装到手机。

## 真实密钥鉴权检查 · 2026-12-05

用户提供密钥后，对应用当前北京按量付费地址的 `/models` 做了真实 HTTPS 请求。返回 HTTP 401，错误码 `invalid_api_key`，错误类型 `invalid_request_error`（约 220 ms）。密钥仅通过关闭回显的标准输入传递，未写入源码、APK 或检查日志。

提供的密钥格式属于套餐专用密钥；无法由前缀区分 Coding Plan 与 Token Plan，也未验证对应订阅是否有效。官方文档明确套餐密钥与按量付费接口不能混用。当前应用需要北京地域的按量付费 API Key。鉴权阻塞，未执行文本生成、图片识别或工具调用实测；本结果不表示这些功能已线上验收。

来源：[百炼接入说明](https://help.aliyun.com/zh/model-studio/use-chat-client-or-development-tool/)、[鉴权错误说明](https://help.aliyun.com/zh/model-studio/error-code-start)。脱敏记录：工作区 `work/bailian-live-debug/result.json`。

## 新密钥真实 API 验证通过 · 2026-12-05

用户随后提供新的按量付费格式密钥，本次真实 HTTPS 请求通过。继续使用现有北京兼容地址和 `qwen3.7-plus`，不需要修改接口或重新打包。密钥通过关闭回显的标准输入传递，未写入任何项目文件、调试日志或 APK，也未自动保存到应用设置。

| 检查 | 结果 | 单次耗时 |
|---|---|---|
| `/models` 鉴权 | HTTP 200；当前三个候选模型均在列表中 | 254 ms |
| 默认模型文本 | HTTP 200，返回“连接成功” | 1089 ms |
| SSE 流式响应 | 返回“连接成功”，finish_reason=stop | 首字 561 ms；完整 614 ms |
| Base64 图片输入 | HTTP 200，将合成红色图片识别为“红色” | 975 ms |
| Coach 工具请求 | HTTP 200，选择 get_diary_context | 1710 ms |
| 工具结果回传 | HTTP 200，根据合成 calories=500 回答“500” | 1124 ms |

这些是少量合成数据的 API 协议检查，不代表食物份量/营养准确率、长时稳定性、浏览器跨域或 Android 真机端到端验收。四次非流式生成合计报告 781 Token，流式调用另有消耗，未据此推算账单。脱敏机器记录：工作区 `work/bailian-live-debug/live-result.json`。

## Android key-test timeout correction (2026-12-05)

The user reported a generic network error approximately five seconds after testing a key. The delivered APK has INTERNET permission. Both Settings and onboarding use OpenAiModelsClient, whose legacy LAN probe capped connection, read, write and total request time at five seconds. The timing matches the report; the device root cause is still unconfirmed because no Android device is connected to ADB.

The probe now allows 20 seconds to connect, 30 seconds for reads/writes and 45 seconds per complete request. ApiKeyTestError supplies shared localized DNS, timeout, TLS and connection diagnostics for both screens; HTTP failures retain their status. Network messages use exception categories without exposing raw messages or credentials. TLS verification and the fixed Bailian endpoint remain in place.

ApiKeyConnectionTest verifies a valid response delayed six seconds, HTTP 401 handling, network categories and omission of sensitive raw error text. These and OpenAiModelsClientTest passed, and assembleDebug succeeded. Delivery metadata is in work/bailian-network-fix/delivery.json at the workspace root. The timestamped connection-fix APK still requires retesting on the affected phone/network; no key is embedded.

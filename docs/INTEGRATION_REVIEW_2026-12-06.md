# 好好吃饭 · 2026-12-06 整合审查

本轮核对了舟舟动线、记忆、百炼接入和局域网健康同步的会话及工作区代码。通用 Android 调试包已生成。当前适合体验与联调，Android 全量回归仍有 74 项失败。

## 用户路径与修复

| 路径 | 审查结果 |
|---|---|
| 首次打开 → 打个招呼 → 舟舟 | 打招呼即可浏览三个主入口。修复 PWA 返回或访问旧欢迎页地址时再次显示欢迎页的问题。欢迎进度写入失败时允许重试。 |
| 舟舟或今日摄入 → 个人信息 | Android 空档案增加资料填写入口。PWA 空档案先展示选填说明，用户主动填写后才展示档案数值。 |
| 舟舟 → 我的资料与记忆 | 浏览器实测保存、修改、暂停、恢复、重开后读取和确认忘记。修复引用开关写入失败时仍显示新状态的问题。 |
| 我的健身计划 | 浏览器实测创建、暂停后刷新、恢复、取消修改和返回聊天。首次使用可以直接跳过。 |
| 设置 → 外部健康数据 | 更换地址或重置进度会清空该连接的来源缓存。已导入的体重、体脂继续保留在身体记录中。读取凭据与保存的服务地址关联。 |
| 首次安装与主题 | 统一启动图标和缺省主题为叶绿。最终 APK 中只有绿色默认启动入口启用。修复部分强调色按钮的文字对比度。 |

## 回归与交付

- Android 单元测试在 UTC 环境运行 2,208 项，2,134 项通过，74 项失败。导航、百炼迁移与模型连接、记忆规则与存储、无档案对话、健康协议、主题与图标相关的 76 项全部通过。
- 浏览器以全新本地数据完成上述动线。Web 单元测试 572 项通过，118 个 JavaScript 文件类型检查通过。品牌颜色、语言清单和 39 项跨端功能矩阵检查通过。
- 健康桥 Python 测试 7 项通过，覆盖本机 HTTP 权限、样本往返与增量读取。未连接 Android 真机，此轮未验证实机安装、手机真实百炼请求或 Apple Watch / S400 至 APK 的实测数据。
- 舟舟对话仍需要有效的百炼连接，共用服务端密钥暂未接入。手动记忆已接入；自动提取和跨端记忆同步仍为后续规格。
- 包标识为 `app.chompass.debug`，版本为 `6.3.1-debug (124)`，支持 Android 8.0 及以上。签名与上一版舟舟通用调试包一致。已验证 APK 签名、ZIP 完整性、主要功能类和构建前后输入。
- 构建产物、项目包目录和桌面副本均为 71,672,760 字节。SHA-256 为 `c7db196fed9f5f483f75a85588f80b05a8f435a3eaea2d64d9ff36c977b825c1`。[项目安装包](../../chompass-local/apk/好好吃饭-6.3.1-整合审查版-2026-12-06-universal-debug.apk)
- 已保存本轮审查前修改文件的覆盖式备份，原有源码检查点和上一版 APK 均保留。[审查前文件备份](../../chompass-local/rollback/好好吃饭-整合审查前改动文件-20261206.zip)

## Android 剩余失败

部分断言要求可切换供应商、备用路由和旧的设置入口，与目前固定百炼的实现冲突。部分模拟网络测试在 JVM 缺少 AndroidCAStore 时提前退出，因此没有验证到后续的食物分析、目标生成和重试行为。端侧模型的低内存保护也有独立的失败用例。单元测试结果不足以确认这些场景在真机上的表现。

| 测试类 | 失败项 |
|---|---:|
| AiCallConfigProfileOverrideTest | 4 |
| AiProfileStoreTest | 15 |
| AIProviderMetadataTest | 1 |
| AiFeaturesGateTest | 1 |
| AiProfileOverrideTest | 4 |
| CoachToolCallIdTest | 1 |
| EntryAutoSplitTest | 4 |
| EntryConstituentDownshiftTest | 6 |
| EntryConstituentSchemaGateTest | 3 |
| FillEntryServiceTest | 5 |
| FoodAnalysisWatchdogTest | 4 |
| GoalTierOverrideTest | 3 |
| GoalTierSelectionTest | 5 |
| OnDeviceFallbackTest | 2 |
| OpenAICompatibleFlatReasoningEffortTest | 3 |
| OpenAIStreamFinishlessRetryTest | 5 |
| OpenAiCoachReasoningEffortTest | 5 |
| ProviderDirectoryAssetTest | 1 |
| OnDeviceLlmGatewayTest | 1 |
| SettingsIndexTest | 1 |

# 教练记忆第一版实现与验证

日期：2026-12-06。这是首个可运行实现的历史交付记录；当前检索增量见 [COACH_MEMORY_RETRIEVAL_V2.md](COACH_MEMORY_RETRIEVAL_V2.md)，完整设计仍见 COACH_MEMORY_FRONTEND_SPEC.md。不能将设计中的所有功能视为已实现。

## 已实现

- Android/PWA 对话页提供资料与记忆入口，无 Key 也可管理本地记忆。
- 对话内百炼专用连接面板，使用固定北京渠道和当前模型发送最小文本测试。成功后保存密钥并启用 AI；测试不携带个人资料。输入不进入聊天/记忆。没有使用用户真实密钥进行联网验收。
- 核心资料复用现有个人设置入口，不复制档案，也不自动新增测量记录。
- 手动填写主题、内容、长期偏好/近期安排；阶段安排以用户本地日历日结束，存储精确的排他结束时间。
- 预览确认；同主题同类型替代、同主题阶段信息临时覆盖长期偏好；阶段到期恢复尚有效的最新基线。
- 来源（手动确认）和更新时间、修改、暂停/恢复引用、按主题忘记（包括其长期、阶段和历史版本）。
- 本地原子提交、版本检查和重复操作去重；未知版本/无法解码数据不静默覆盖。
- 对话注入有效记忆，展示最近一次请求实际提供的记忆清单；Android 不再因缺少身体档案阻止聊天。
- 每次记忆变化提升版本；聊天消息记录上下文标识。修改、暂停、忘记或阶段到期后，旧上下文消息不再发送给模型，但 UI 历史可回看。
- 模型请求前后和工具循环内校验上下文；变更后拒绝旧回复/建议继续返回。禁止声称模型已自动保存记忆。
- PWA 数据库从 v9 升至 v10，新增独立 coachMemory store；全量清除用户数据包含它。Android 使用现有 DataStore 模式保存独立 coach_memory_v1 状态。

## 第一版明确边界

- 只支持手动确认的普通偏好和有明确结束日期的阶段安排。没有自然语言自动提取、经验记忆、复核提醒、临时对话或语义检索。
- 主题由用户填写并复用；仅同一规范化主题执行冲突规则，不会识别不同主题文字间的语义矛盾。
- 每次提供全部当前有效的已启用记忆（最多30条，每条400字），由模型按相关性使用；不是已实现语义召回系统。
- “引用记忆”开关只控制新记忆层；原有个人档案、业务工具数据、旧版 userContext 仍依原逻辑处理。界面明确解释此范围，不承诺完整的类别级权限。
- 为可靠隔离旧信息，任何记忆变更都会开启新的模型上下文边界，可能丢失上一段话的指代；历史显示不删除。尚未做细粒度消息片段隔离和摘要重建。
- 忘记操作擦除同主题的内容/来源，保留最小记录标识及操作去重信息。与原档案或旧版 userContext 中独立存在的同一事实不会联动删除，需要在对应入口修改。
- 核心资料当前复用既有编辑页；尚未实现设计中的多步分类初始化、逐项批量保存或引导中断恢复。
- 尚未提供新记忆的导入、导出和跨端同步。新功能文案当前为中文；其他语言统一资源化待补。

## 实现索引

- Android：models/CoachMemory.kt、data/CoachMemoryRepository.kt、ui/coach/CoachMemorySheet.kt、ui/coach/CoachConnectionSheet.kt、CoachViewModel/ChatService 接入。
- PWA：lib/memory/core.js、lib/memory/store.js、components/coach-memory.js、components/coach-connection.js、coach-view/ai/coach 接入。
- 本地 schema：contracts/coach-memory/v1.schema.json。
- 共享场景：testdata/parity/coach_memory/lifecycle.json。

## 验证

- Web 项目规定的 `npm test`（TZ=UTC）全量572项通过，包含记忆请求边界测试。
- Web JavaScript 类型检查通过；修正首次引导已有的两个 DOM 类型标注问题。
- Android 共享生命周期、幂等/并发存储、无档案请求、上下文变化拒绝旧回复与既有提示词测试：16项通过；assembleDebug 成功。
- 扩展尝试了旧 CoachToolCallIdTest 和 OpenAiCoachReasoningEffortTest：共6项失败，其旧供应商配置在固定百炼环境下触发 JVM 不支持的 AndroidCAStore。本次没有把这些失败标记为通过，也未改回多供应商架构。
- 已启动本地 PWA 预览。浏览器控制连接断开，原生控制连续超时；未完成可靠的点击/视觉验收，也未进行 Android 真机测试。

构建日志：../../chompass-local/memory-android-build.log；Web 日志：../../chompass-local/memory-web-tests.log。

## 本地交付

- ARM64 调试安装包：[舟舟记忆第一版 APK](../../chompass-local/apk/zhouzhou-memory-2026-12-06-arm64-debug.apk)。
- PWA 预览：http://localhost:8787/ （依赖本地预览服务运行）。

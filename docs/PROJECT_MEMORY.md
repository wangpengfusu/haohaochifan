# 好好吃饭 project memory

2026-12-10，项目对外统一使用「好好吃饭」，作者为王鹏。源码与体验版入口见 [项目主页](https://github.com/wangpengfusu/haohaochifan)，上游来源和版权见 [NOTICE](NOTICE.md)。

Last reviewed: 2026-12-07. This is the durable orientation note for future work in this repository. It records architecture and major user-facing flows, not a claim that every listed feature is currently shipped. Product direction and priority are captured in `PRODUCT_PLAN.md`; for delivery status, check `CHANGELOG.md`, `PARITY.md`, and the referenced implementation.

## Product and system shape

好好吃饭 is a local-first food diary and body-metrics tracker with two independently implemented clients: a native Android app and an installable PWA. Android is the product of record and has device capabilities such as Health Connect, widgets, offline food indexes, BLE scale support, and optional on-device food analysis. The PWA is a no-bundler companion built with native Web Components and ES modules; it shares the daily-driver use cases and interoperates through versioned data formats. There is no 好好吃饭-hosted account or cloud-sync backend. Optional AI calls use a fixed Alibaba Bailian channel with a user-supplied key (local fork, 2026-12-05); optional sync targets user-hosted WebDAV.

## Architecture map

- **日记与任务身份（2026-12-20）** 日记 1.6、1.7 新增可选的条目字段 `entry_id`，缺少目标时用 `target_unset` 表示。旧文档继续可读。[H5 导入预览](../web/app/src/features/settings/meal-import.js)与 Luli 归档按日记 ID 比对，保留已删除记录的冲突选择。日记删除联动清理已吃任务，新归档排除孤立任务。[Android 记餐 ZIP](../android/app/src/main/java/app/chompass/data/FoodArchive.kt)按实际关联收集图片。

- **周回顾 V2（2026-12-19）** 健身计划从所选训练周打开回顾，按训练任务 ID 匹配打卡和反馈。已完成、部分完成都计入运动天数，所有已练日都有实际时长才合计分钟。训练进度的分母为全周正式安排，应练统计仍截至当日。回顾编辑在同一事务更新打卡与反馈。单次短版和出差周移至调整安排。见 [Android](../android/app/src/main/java/app/chompass/data/TrainingReview.kt) 与 [PWA](../web/app/src/features/fitness/weekly-review.js)。

- **Android 食材与中餐评测（2026-12-19）** [食材候选](../android/core/model/src/main/kotlin/app/chompass/models/IngredientPreference.kt) 先经用户核对，持久偏好沿用图谱版本校验和替换关系，单餐例外放在 [MealDraft](../android/app/src/main/java/app/chompass/data/MealWorkflow.kt)。[菜单](../android/app/src/main/java/app/chompass/data/MealGraph.kt) 按概念逐项核对，实吃反馈关联授权批次与建议编号。[中餐评分器](FOOD_ACCURACY_BENCHMARK.md) 使用独立的上桌和实吃参考值。离线回放随 [Android CI](../.github/workflows/android.yml) 运行，盲测结果需配对采集。

- **Android module boundaries (2026-12-12):** [core:model](../android/core/model/build.gradle.kts) contains the JVM-only Luli memory, evidence, guide and chat models. [core:data](../android/core/data/build.gradle.kts) owns month files and recovery of malformed JSON. [core:ai](../android/core/ai/build.gradle.kts) depends on the model module for history selection, text and image budgets and model capacity. Room, Android DataStore and HTTP adapters live in the app. Both clients use the [request manifest contract](../contracts/context-manifest-1.0.schema.json). The app assembles [DiaryQuery and MealWriter](../android/app/src/main/java/app/chompass/data/DiaryOperations.kt) with FoodRepository and [FoodAnalysisSession](../android/app/src/main/java/app/chompass/services/ai/FoodAnalysisSession.kt) with FoodAnalysisService. Analysis progress belongs to the service. Demo-data generators live under debug sources and are available to release unit tests via the fixtures directory.

- **选餐三类图谱（2026-12-13）** [偏好裁决](COACH_MEMORY_GRAPH.md) 增加工作日晚餐、点面场景和汤面偏好。[Android](../android/app/src/main/java/app/chompass/data/MealGraph.kt) 和 [PWA](../web/app/src/features/diary/meal-graph.js) 使用本次菜单候选与建议编号关联用户核对的配料、选择和实吃。行为比较需单独开启，按授权批次和 28 天窗口重算，一次试用在推荐事务中核验。数据沿用本机记忆及餐食任务。

- **下一餐与回顾（2026-12-13）** [Android Room v6](../android/app/src/main/java/app/chompass/data/MealWorkflow.kt) 与 [Web IndexedDB v15](../web/app/src/features/diary/meal-task.js) 以任务 ID、修订和代次核对写入。待吃保留计划快照，营养待补单独计记录天数，确认实吃才进入日记合计、同步和健康队列。完整日均以用户确认为准。训练周调整与单次缩短分别生效，实际完成和反馈独立保存。统计见 [Android](../android/app/src/main/java/app/chompass/data/WeeklyReview.kt) 和 [PWA](../web/app/src/features/fitness/weekly-review.js)。

- **Android feature modules (2026-12-12)** — The app depends on four JVM libraries. [Diary](../android/feature/diary/build.gradle.kts) owns logging dates and request lifetimes. [Coach](../android/feature/coach/build.gradle.kts) selects evidence windows, aggregates evidence and prepares the prompt. [Fitness](../android/feature/fitness/build.gradle.kts) interprets plan history through revision and check-in interfaces, calculates trends and adherence. [Settings](../android/feature/settings/build.gradle.kts) reads diary ZIP files and builds settings JSON. Compose, ViewModels, the Room implementations of the two interfaces, and [document I/O](../android/app/src/main/java/app/chompass/ui/settings/DataFileActions.kt) run in the app module.

- **Contract checks (2026-12-12)** — [Verification](../scripts/verify.py) and the [preview workflow](../scripts/package_debug_preview.sh) resolve the schema interpreter from `CHOMPASS_SCHEMA_PYTHON`, then `.chompass-tools/schema-python/bin/python` under the workspace, then `python3`. Use a Python 3.12 environment with the [pinned schema dependencies](../scripts/requirements.txt).

- **Android app:** Kotlin / Jetpack Compose. `MainActivity` and `ChompassApp` establish the app shell and navigation; feature UI is grouped under `ui/home`, `ui/progress`, `ui/coach`, `ui/settings`, and `ui/onboarding`. ViewModels own screen state and coordinate repositories/services.
- **Domain and persistence:** `models/` contains food, nutrition, goals, body metrics, tracker, and chat types. `data/` repositories and preference stores own local persistence and feature-specific reads/writes. Export/import and merge logic live under `export/` and `sync/`.
- **Capabilities:** `services/` contains calculations, barcode and food lookup, AI provider clients, notifications, Health Connect, offline indexes, and on-device inference. `services/ai/` adapts providers; feature code uses these services instead of embedding provider protocols in screens.
- **PWA:** `web/app/` is the deployed app shell; `web/app/src/components/` contains UI components and `src/lib/` contains core calculations, AI, localization, and helpers. It uses browser-local persistence and plain ES modules. `web/README.md` documents its runtime and commands.
- **Cross-client compatibility:** `contracts/` holds versioned JSON Schemas for diary, body metrics, meal shares, and sync. `testdata/parity/` holds shared golden fixtures. Kotlin and JavaScript implementations remain separate; parity checks guard wire shapes and selected formulas/defaults rather than sharing one runtime.

## Core food logging flow

1. The user starts from a supported entry path: text, photo, voice, barcode, food search, saved food/meal/recipe, share import, or manual entry.
2. AI paths call a configured cloud or supported local provider; lookup paths query online/offline food data. These produce a draft/result rather than immediately committing a diary record.
3. The user reviews and can edit meal, time, serving/grams, constituent foods, and nutrition fields. The review stage is the confirmation boundary for estimates.
4. Confirmed entries are written through the food repository to local diary storage. Home totals and progress views derive from the persisted records; exports and optional sync serialize them through versioned formats.

Key Android references: `ui/home/`, `ui/home/HomeViewModel.kt`, `services/ai/FoodAnalysisService.kt`, `data/FoodRepository.kt`, `export/DiaryExporter.kt`, `export/DiaryImporter.kt`. The PWA equivalents are in `web/app/src/components/`, `web/app/src/lib/ai/`, and `web/app/src/lib/chompass-core/`.

## Other durable flows

- **Goals and progress:** profile/settings values feed calculation and goal services; recorded weight, body composition, food, and optional trackers feed date-range summaries, charts, and forecasts. Formula changes require checking both Kotlin and PWA implementations plus the calculation register and parity fixtures.
- **Coach:** a provider-backed chat can read a bounded, relevant snapshot of diary/profile data. Proposed record-changing actions are presented for user confirmation before repositories persist them. Chat history is local to the client.
- **Interoperability:** import/export and meal sharing use versioned contracts with legacy import support. User-hosted sync uses merge/revision logic; Android and PWA do not transparently synchronize through a 好好吃饭 service.
- **Android integrations:** Health Connect, widgets/notifications, BLE scales, offline indexes, and on-device food inference are platform-specific. Do not assume feature parity means identical UI or capabilities; use `docs/PARITY.md`.

## Earlier new-user entry flow (2026-12-05, superseded)

The 2026-12-05 option to choose between **Explore first** and **Get started** was superseded by the 2026-12-06 user direction below. Its profile/goal safety rules still apply to the separate optional plan setup flow. The earlier technical review remains historical context in `docs/NEW_USER_FLOW_TECH_REVIEW.md`.

## First-session and primary-navigation redesign (local debug build, 2026-12-06)

Historical implementation: the personal-information placement and separate plan editor described in this section were superseded by the 2026-12-07 flow below.

The welcome screen progressively presents the three lines “舟舟只希望你 / 好好吃饭 / 好好睡觉”, the existing waving pear markup in `../chompass-local/tuantuan-redesign-v1.html`, and the “打个招呼” action. A progressive reveal brings in the title, character, and action. No generated mascot asset is requested. The action opens 舟舟 conversation as the first primary tab. The three primary tabs are 舟舟, 今日摄入, and 我的健身计划. 舟舟 is the conversation-centered replacement for the old Coach tab. 今日摄入 keeps existing diary content and adds a collapsed personal-information section. Settings are secondary and reachable from the expanded personal section. The fitness plan is optional. New users can browse without adding a meal, taking a photo, filling in a profile, or creating a fitness plan.

The local Android and PWA builds implement this flow. Welcome routes, the three-tab navigation, expandable profile summary, and local-only fitness-plan editor have been added to source. The Android debug build and navigation tests pass. Weekly training schedules support editing, pause, and resume. The fitness plan is stored in platform-local preferences and currently has no cross-device sync contract. See `docs/PRODUCT_PLAN.md` and `../chompass-local/tuantuan-redesign-v1.html` for the user flow and visual reference. Check source, `docs/CHANGELOG.md`, and `docs/PARITY.md` for delivery status.

## Coach onboarding and memory linkage (proposal, 2026-12-06)

The user requested linking Coach onboarding with the memory design. See [COACH_ONBOARDING_PLAN.md](COACH_ONBOARDING_PLAN.md) for the connection/profile flow and [COACH_MEMORY_PLAN.md](COACH_MEMORY_PLAN.md) for the shared lifecycle. Confirmed onboarding inputs initialize memory; subsequent conversations propose updates; “我的资料与记忆” exposes inspection, correction and forgetting. Credentials remain outside memory, profile and business repositories remain authoritative, and temporary overrides differ from permanent replacements. The proposed first release includes basic provenance, validity, conflict resolution and deletion alongside onboarding. These are design proposals, not shipped persistence or synchronization contracts.

## External health LAN bridge (2026-12-06)

User requested synchronizing iPhone Shortcuts health samples into the Android APK through the development computer, without renting a server or installing this project's iOS app. `tools/health-bridge/server.py` implements a single-person Python standard-library/SQLite service with separate upload/read bearer keys and versioned incremental reads. `services/externalhealth/` and `ui/settings/ExternalHealthSection.kt` add a manual Android connection/import flow under Health Data. Weight/body fat reuse repository file-import paths (including existing profile updates, without Health Connect write-back); steps/active energy remain source-separated imported-sample summaries on the connection page, not calorie-budget or Coach activity inputs. This is optional local HTTP with explicit consent and private IPv4 validation, not a hosted account/backend or automatic cloud sync.

Contract and shared fixtures: `contracts/external-health/`, `testdata/parity/external_health/`. User operating guide: [HEALTH_BRIDGE_SOP.md](HEALTH_BRIDGE_SOP.md). Credentials remain in the existing encrypted KeyStore; provenance/cursor cache is excluded from Android backup. Retries deduplicate and same-identity value corrections upsert; upstream deletions do not propagate. Sleep/heart rate and automatic Android background pulls are outside this first version. Device authorization, home-network reachability and actual iPhone-to-APK acceptance must be validated by the user; automated tests do not establish that real devices have been connected.

Delivery verification: Python server tests (7) and Kotlin contract tests (3) passed; debug APK assembled and copied to `../chompass-local/apk/好好吃饭-局域网健康同步-2026-12-06-debug.apk` with a SHA-256 sidecar. Source was built alongside the current local UI work; this is a development APK, not an upstream release.

## 个人信息与 Apple Watch（2026-12-10）

用户确认健身计划 V2 设计。Android 和 PWA 的每周训练下方直接显示个人信息，撤下该页的饮食建议卡；已确认的饮食计划继续供今日摄入与 Luli 使用。个人信息把身高、年龄放在标题旁，体重、体脂率、步数和活动能量用同一指标区。

Android 从既有局域网桥接缓存读取 Apple Watch 来源样本，今日值和近七天趋势均按样本开始的本地日期统计。手表活动切换使用原有趋势交互，设置入口打开外部健康导入。尚无样本的日期保持空缺，零值样本显示为零。网页端保留指标位置并提示在 Android 导入查看。详见 [导入说明](HEALTH_BRIDGE_SOP.md)。

## Maintenance and verification boundaries

The complete proposed Coach memory/UI contract is [COACH_MEMORY_FRONTEND_SPEC.md](COACH_MEMORY_FRONTEND_SPEC.md), added on 2026-12-06. It specifies page/component behavior, session-only versus persistent actions, command/version contracts, context provenance, deletion and failure states. Use it as the design handoff entry point; it does not establish shipped behavior.

- Before describing a feature as shipped, check `docs/CHANGELOG.md` and its feature-specific status/source. `docs/GROUNDED_ENTRY.md` is explicitly WIP; the production UI is feature-flagged off. On-device food analysis is optional and distinct from cloud AI; Coach requires a cloud provider.
- Changes to JSON wire formats require a new/updated contract version, strict importer compatibility, and parity fixtures. Changes to shared calculations/defaults require synchronized Kotlin/PWA updates and golden tests.
- PWA uses native ES modules and deploys static files. Generate and verify its offline asset inventory using the commands in [web/README.md](../web/README.md).
- This note was created from repository documentation and source inspection on 2026-12-05. It does not establish who authored or owns the product, and it does not replace source verification.

## Bailian-only model channel (2026-12-05)

User requested a single Bailian channel, without provider switching or fallback. Android and PWA food analysis, goal calculation and Coach now use the Beijing OpenAI-compatible endpoint `https://dashscope.aliyuncs.com/compatible-mode/v1`, with `qwen3.7-plus` as default and thinking disabled. The model picker offers Qwen3.7-Plus, Qwen4-Max and Qwen3-VL-Plus (all selected for image + text workflows). Speech remains a separate subsystem.

Android `models/Bailian.kt` and `data/PreferencesStoreAi.kt` enforce one fixed profile and endpoint even before startup migration completes. Only an existing Beijing Bailian credential can migrate to the new credential slot; unrelated vendor keys are never reinterpreted. Historical provider enum values are retained to decode old data, not as selectable channels. PWA `lib/ai/providers.js` exposes only Bailian, while `key-storage.js` uses a separate `provider:bailian` slot; old vendor keys are not used. Users without a migrated Bailian key must enter a Beijing key in Settings. No shared key is embedded.

The settings and onboarding surfaces expose model and key, not provider/profile/fallback selection. Validation status and delivery details are recorded in `docs/BAILIAN_MIGRATION.md`.

## Coach memory first implementation (2026-12-06)

The first local memory implementation adds confirmed manual preferences and dated phase entries on Android and PWA. Shared lifecycle fixtures cover temporary overrides, permanent replacements, forgetting and stale-write rejection. Android stores schema v1 in a dedicated DataStore value; PWA DB v10 adds a coachMemory store. Credentials remain separate. Memory changes/expiry change the context key so old chat messages remain visible but are excluded from later model payloads; request guards reject stale results. Missing profile no longer blocks Android chat. The 2026-12-06 v1 used bounded all-active-memory injection and exact-topic conflict matching; its validation record is [COACH_MEMORY_IMPLEMENTATION.md](COACH_MEMORY_IMPLEMENTATION.md). The 2026-12-09 query-aware retrieval increment and its remaining boundaries are documented in [COACH_MEMORY_RETRIEVAL_V2.md](COACH_MEMORY_RETRIEVAL_V2.md).

## Coach memory query-aware retrieval (2026-12-09)

Android and PWA now tag manually confirmed memory with an optional domain (`food`, `fitness`, `routine`, `general`) and select prompt memories using deterministic query-domain filtering, topic bigrams/aliases, stable ranking, and a bounded context budget. Legacy records without a domain remain readable as `general`. Same-topic phase override and forgetting are domain-scoped. The shared mock evaluation set has normal and challenge cases and is exercised by both platform test suites. This remains lexical—not semantic—retrieval; it does not add automatic extraction, persistent context manifests, experience memory, or sync. See [retrieval v2 implementation and eval](COACH_MEMORY_RETRIEVAL_V2.md).

## Local memory graph and resolver (2026-12-10)

Android and PWA resolve bounded food-preference statements into concept-keyed assertions. Confirmation atomically records a source message ID, applicable scope and time, and the replacement/override targets. Local v2 is read alongside unchanged v1 manual records. Recognized source messages stay device-local, while confirmed selections can inform Coach requests. See [graph scope and shared mock evaluation](COACH_MEMORY_GRAPH.md).

## Luli context design (proposal, 2026-12-12)

The [context design](COACH_CONTEXT_DESIGN.md) specifies task-driven reads, historical plan revisions and temporary overrides, diary completeness and explicit aggregate denominators, per-request source manifests, business dependency checks and plan confirmation revisions. The proposed implementation order starts with historical data and consistency, then introduces temporary plans and comparative retrieval evaluation. Its current-state table maps the proposal to Android and PWA source. Existing memory retrieval, graph rules and confirmation transactions provide the implementation baseline.

2026-12-12，Android 和 PWA 将记忆管理入口移到「设置 → 记忆管理」。本地记忆可在未连接百炼时管理。聊天内仍可确认由当前消息触发的记忆提议。[Android 设置](../android/app/src/main/java/app/chompass/ui/settings/SettingsScreen.kt) · [PWA 设置](../web/app/src/components/settings-view.js)

## Integrated debug review (2026-12-06)

The integrated Android debug build includes the three-tab flow, manual Coach memory, Bailian connection and optional external health bridge. The new-user profile entry and health-source isolation were corrected in review. Browser flow checks passed. Android reported 2,134 of 2,208 tests passing. Review findings, test scope, remaining failures, artifact checksum and rollback files are recorded in [the integration review](INTEGRATION_REVIEW_2026-12-06.md).

## 舟舟对话引导与冷启动修复（2026-12-06）

打招呼完成后，下次冷启动直接进入舟舟，启动状态只依赖欢迎进度。Android 启动图使用绿色梨子舟舟。未连接时，用户在对话输入框发送自己的北京百炼 Key。客户端向固定百炼端点验证并加密保存，凭据不会加入消息历史。连接后，舟舟展示可跳过的身体资料卡，支持独立填写体重、身高和体脂率。已填值作为本人提供的参考资料，在没有完整档案时供对话和今日摄入展示。随后可进入健身计划或直接聊天。跳过和完成状态保存在设备上。


## 对话确认资料与健身计划（2026-12-06）

舟舟聊天页移除「资料与记忆」及记忆引用入口。模型根据已知对话自然总结，提示词包含用户要求「最后给用户出的计划要尽可能完整和有人味」。个人信息通过 propose_profile_details 形成确认卡，确认后合并已有参考资料和完整档案，今日摄入直接展示。已确认的参考资料无需重复填写，缺少完整档案时继续保持可选。
健身计划通过 propose_fitness_plan 返回名称、完整内容、训练日和时长。草案在本地持久化，支持修改与确认。确认时原子写入正式计划并清除草案，重复确认或过期草案不会覆盖新计划。我的健身计划显示完整内容，编辑日程或暂停恢复时保留内容。可用器械、目标或时间未知时由舟舟询问或标明假设。
验证包括 Android 模拟工具调用与事务测试、PWA 浏览器全链路。自动提取跨会话长期偏好的专门存储仍需后续实现，当前自动总结基于可见聊天上下文和已确认资料。


## 舟舟确认计划同步两页（2026-12-07）

确认方案以结构化 `propose_fitness_plan` 草案为准，新增可选 `nutrition`：每日热量、蛋白质/碳水/脂肪克数、饮食安排。确认卡可同时编辑饮食和训练；明确发送“确认计划”等短句且存在待确认草案时，客户端直接执行确认事务，不让模型口头承诺代替保存。普通方案讨论仍生成待确认草案。

Android DataStore / Web IndexedDB 在一次事务内写正式计划、更新已存在档案的营养目标、清除草案并完成引导。已确认的每日目标使用明确克数，停用会覆盖它的旧日型计划和蛋白质按体重模式。无完整档案时不伪造年龄、性别，今日摄入从正式计划读取营养目标。Android HomeUiState 必须在 equals/hashCode 中包含 coachPlan，并订阅其 Flow，避免 StateFlow 丢掉计划刷新。Web 仪表盘以是否有目标为展示条件，不能再以有无完整档案判断。

只修改训练且省略 nutrition 时保留已有饮食计划；有 nutrition 的重新确认替换目标。成功回执明确两页已更新，训练专用草案则明确饮食目标沿用原值。营养数字校验整数、范围及热量与宏量能量的一致性，失败与过期草案不写入。营养计划记录本地生效日期，缺少档案的旧日期不回填新目标；此本地偏好扩展尚无跨设备同步契约。实现见 `models/FitnessPlan.kt`、`data/PreferencesStoreProfile.kt`、`ui/home/HomeViewModel.kt`、`web/app/src/lib/coach-plan.js`。此功能已做模拟模型调用和浏览器回归，未做 Android 真机验证。

## 个人资料归位、按时间分餐与对话制定计划（2026-12-07）

来源：用户本次明确要求迁移个人信息、按每餐具体时间归类，并澄清鼓励标签的位置是「今日摄入的餐食卡片」。Android 与 PWA 的个人信息汇总现统一放在「我的健身计划」，读取舟舟已确认的同一份资料，无需重复填写；设置仍收在展开的资料区。今日摄入只呈现饮食记录与目标。

餐食显示本地 `HH:mm`，默认时间段为早餐 05:00–10:59、午餐 11:00–13:59、晚餐 17:00–20:59、夜宵 21:00–04:59，其余为零食；用户可明确选「这次是零食」覆盖自动归类。默认时间段是本次实现约定，未声称是用户指定的健康标准。编辑具体时间会重算自动餐次，手动零食不随时间变化。存储沿用可扩展的 mealType 字符串：显式零食为 `snack`，时间自动得到的零食为 `other`，夜宵为 `late_snack`。展示和模型读取都按时间与显式零食标记推导，避免把自动零食误当永久覆盖。跨较远时间的同类记录显示离散时刻，不拼成连续一餐。核心见 [DiaryMealTiming.kt](../android/app/src/main/java/app/chompass/models/DiaryMealTiming.kt) 和 [diary-meal.js](../web/app/src/lib/diary-meal.js)。

餐食卡片使用更紧凑的缩略图、时间与热量排版，原宏量数字标签替换为最多两个轻量鼓励标签。优质碳水、补充蛋白质、吃到蔬菜啦等依据食品名称及营养值生成，不能从名称可靠判断时使用「认真吃饭了」。详情中的营养数据保持可查。

所有制定、修改、暂停和恢复训练计划的入口统一携带意图转入舟舟，移除独立计划编辑器；未连接百炼时先保留意图，连接后继续。舟舟生成包含完整计划的确认草案，用户确认后原子更新正式计划，今日摄入和我的健身计划订阅同一份正式数据。暂停只暂停训练并保留饮食目标；`paused` 仅接受布尔值。Android 使用进程内 CoachRequests，Web 使用会话内待处理请求，不新增云同步或自动应用未确认草案。实现见 [CoachRequests.kt](../android/feature/coach/src/main/kotlin/app/chompass/ui/coach/CoachRequests.kt)、[FitnessPlanScreen.kt](../android/app/src/main/java/app/chompass/ui/home/FitnessPlanScreen.kt)、[coach-view.js](../web/app/src/components/coach-view.js)。验证与回滚见 [本次审查](MEAL_CHAT_REVIEW_2026-12-07.md)。

## 舟舟图片输入交互（2026-12-07）

用户反馈图片附件下输入框臃肿、选图后无法获得反馈。Android 与 PWA 统一采用圆角卡片、独立图片行和「＋」相册/拍照菜单；不再用整块高胶囊裁切附件与发送按钮。选一张图即可显示准备状态与预览，文字可不填，发送时自动补入看图请求。读取失败显示就地提示，发送中禁用重复操作，网络失败保留图片和文字供重试，同一失败消息在当前页面重试不重复追加。

Android 图片读取和 JPEG 压缩移到 IO 线程，输入最大 20 MB，传模型最长边 1600，聊天缩略图最长边 700；图库读取限额在流读取中执行，避免一次读入超大文件。Web 同样限制输入大小、归一化 JPEG，附件存在组件状态中，重新渲染不丢失；取消选择保持原附件，移除后可以重新选同一张。Android 选图或输入时收起快捷提问。未授权相机和实际厂商图库行为仍需真机验收。

源码：[CoachInputBar.kt](../android/app/src/main/java/app/chompass/ui/coach/CoachInputBar.kt)、[CoachScreen.kt](../android/app/src/main/java/app/chompass/ui/coach/CoachScreen.kt)、[coach-view.js](../web/app/src/components/coach-view.js)。可重复浏览器回归：[coach-photo-browser.mjs](../tools/ui-tests/coach-photo-browser.mjs)。本次保存于本地 `fix/zhouzhou-photo-composer` 分支，交付审查见 [PHOTO_COMPOSER_REVIEW_2026-12-07.md](PHOTO_COMPOSER_REVIEW_2026-12-07.md)。

同日补充复查：Android 草稿与图片准备状态由 CoachViewModel 持有，离开再进入界面或重建 Compose 不再清空未发送内容；照片读取协程使用 ViewModel 生命周期。Web 未发送草稿仅保存在当前页面会话内存，切 Tab 返回恢复，关闭/刷新页面不保证恢复；已发送图片以 480px 缩略图保存到本地聊天历史。Web 离开舟舟页会中止模型请求，并在接收回复后再次检查取消状态，防止旧回复覆盖新页面历史；返回后可以重试同一条消息而不重复追加。其他页面发起计划对话不携带、不清除当前未发送图片。上述流程已做自动化复查，仍无 Android 真机连接。

## Luli 对话框快捷入口（2026-12-19）

连接后，空白输入行下方固定显示「不知道吃什么，Luli推荐」和「吃完拍照」。前者直接询问下一餐，后者打开相机，拍完可补充文字再发送。相册、记一餐、拍菜单选餐、待办和可用的快捷提问放在「＋」中。编辑草稿时两个小入口收起，拍照可从「＋」打开。见 [Android 输入区](../android/app/src/main/java/app/chompass/ui/coach/CoachInputBar.kt) 和 [PWA 对话页](../web/app/src/components/coach-view.js)。

## Starter plan adoption (2026-12-20)

The [Android](../android/app/src/main/java/app/chompass/ui/home/FitnessPlanScreen.kt) and [PWA](../web/app/src/components/fitness-plan-view.js) plan cards display the weekly preview and use the weekly review’s existing adoption transaction. Only sessions prescribed by formal plan versions count toward training progress.

## Zhouzhou food companion (2026-12-07, feature branch)

The approved big-ear/star character supersedes the pear mascot. Android welcome,
launch splash and chat, and PWA welcome/chat use source-controlled vector art.
Chat shows a compact 68 × 59 companion at upper left; the remaining screen is
conversation. The old chat title and oversized empty-state mascot are removed.
From 2026-12-20, both clients require a separate opt-in for costumes and origin stories in AI settings. The master AI switch must also be on. A chat photo or the last food-analysis photo can then trigger an extra request to Bailian Beijing. See [Android](../android/app/src/main/java/app/chompass/services/ai/FoodAnalysisService.kt), [PWA meals](../web/app/src/lib/ai/food-analyze.js) and [PWA chat](../web/app/src/components/coach-view.js).
AI returns only validated food name,
shape (bun/bowl/round/leaf/slice), hex color and exactly two origin sentences.
Each sentence is limited to 24 Unicode code points including punctuation (48 total).
This is procedural headgear generated from AI parameters, not raster image generation.
No model-produced HTML/SVG is executed. Uncertain origins must be labeled as such;
these snippets are AI knowledge, not independently researched citations.
Latest photo wins; previous pending results are cancelled/superseded. Failure or
non-food input restores the base character and cannot block chat or food logging.
Companion state is process/session-local and stores no photos. It resets on reload.
Implementation: web/app/src/lib/ai/food-companion.js and
android/app/src/main/java/app/chompass/services/ai/FoodCompanion.kt.

## 全窗口集成基线（2026-12-07）

最终集成分支为 `integration/final-20261207`，独立工作区 `chompass-local/integration/final-2026-12-07`。汇总舟舟形象、图片输入 v2、百炼通道、网络和 UI/语言测试修复；冲突保留形象模块与图片输入新逻辑，禁止用旧副本全量覆盖该集成。来源提交见 [FINAL_INTEGRATION_2026-12-07.md](FINAL_INTEGRATION_2026-12-07.md)。最终测试与包校验以冻结提交报告为准。

## Luli 薄荷绿形象（2026-12-14）

用户选用交互设计稿中浅绿皮毛、浅黄耳朵、额头带星星的大耳朵原图。Android 的欢迎、对话、餐卡和健身计划共用 [Luli 资源](../android/app/src/main/res/drawable-nodpi/luli_mascot.png)，默认绿色桌面图标使用带透明边距的同款图。PWA 和 GitHub README 共用 [同一张 PNG](../web/app/icons/luli.png)，PWA 离线清单随图片更新。现有食物头套继续叠加在角色图上。

2026-12-19，浏览器标签、安装图标、官网、分享图、应用商店和 Android 各启动器主题统一使用薄荷绿 Luli。[图标脚本](../scripts/generate_icons.py) 从[矢量原图](../scripts/assets/chompass_icon_mark.svg)生成素材，浏览器小图标使用加粗的头像。更新命令见[素材说明](ASSET_CREDITS.md#app-icon)。

2026-12-20，Android 和 PWA 聊天页的 Luli 高度减半至 28.5 dp 或 28.5 CSS px。问候、识图中、食物起源每次展示 3 秒，随后收起气泡和底框，聊天区回收全部高度。点击小 Luli 可重播，切换照片或收到结果会重新计时。实现见 [Android 对话顶部](../android/app/src/main/java/app/chompass/ui/coach/FoodCompanionHeader.kt) 和 [网页版对话顶部](../web/app/src/components/food-companion.js)。

## Luli 形象与启动欢迎页（2026-12-07）

用户体验整合包后要求恢复启动欢迎页，将舟舟改名 Luli，并使用本次提供的浅棕色、蓝色爱心耳朵手绘原图。Android 和 PWA 使用同一裁切去纸底的 PNG 资产，Android 原生启动图也使用 Luli。普通冷启动再次展示欢迎页，打招呼后进入聊天，已完成的连接及聊天历史继续保留；已有用户的系统快捷入口和直接业务链接按原目标进入。Web 在普通页面重新加载时重新展示欢迎页，当前页面内切换 Tab 不触发欢迎。

聊天顶部独立圆角模块只展示 Luli 和带尖角的气泡，默认问候、识图中和两句食物起源随图片识别状态切换，提示词使用亲切自然的 Luli 口吻。既有食物头套继续依据受限参数绘制。移除聊天重置入口及聊天消息的助手标记。数据存储键与路由沿用原标识，避免旧版记录失效。实现见 `WelcomeScreen.kt`、`FoodCompanionHeader.kt`、`CoachMessageBubble.kt`、`web/app/src/components/food-companion.js` 和 `web/app/src/app.js`。本地集成基线 `f56f165`。


2026-12-09，用户要求把启动与欢迎合成一个页面，并放慢文字逐字出现的节奏。Android 的系统启动窗口使用透明图标，Luli 从 Compose 欢迎页首帧出现。Android 和 PWA 在同一页以每字 150 毫秒的间隔和 240 毫秒的线性淡入依次显示三行文案，最后显示打招呼按钮。Android 实现见 [WelcomeScreen.kt](../android/app/src/main/java/app/chompass/ui/onboarding/WelcomeScreen.kt)，PWA 实现见 [welcome-view.js](../web/app/src/components/welcome-view.js)。

## 今日摄入餐卡（2026-12-07）

保留原热量仪表盘和营养进度，移除今日摄入中的独立饮食计划卡。每条食物记录恢复克数营养标签，默认展示碳水、蛋白质，保留用户已有标签选择。每个已记录餐次底部显示小尺寸 Luli 头像、训练关联和一句鼓励。依据当天已确认且未暂停的周训练计划、当天日期及该餐已记录的营养数据选择反馈；历史日期或没有有效计划时展示普通鼓励。现有食品编辑、详情、滑动操作和已确认营养目标继续使用原有数据流。Android 见 HomeFoodLog.kt、HomeScreen.kt，PWA 见 diary-view.js、diary-meal.js。

## 健身计划 V2 与底栏基准（2026-12-07）

用户批准 [V2 设计稿](design/fitness-plan-v2.html) 的底栏并要求后续设计沿用。Android 和 PWA 使用居中的悬浮圆角底栏，线性图标与文字横排，浅绿底标记选中。三个入口依次为 Luli、今日摄入、健身计划。修改样式、顺序、命名或交互前必须得到用户明确授权。详见 [AGENTS.md](../AGENTS.md)。

2026-12-11 起，用户指定以半透明玻璃胶囊标记当前项，边缘带细高光。切换时，同一个胶囊沿当前移动方向拉长，抵达后回弹至目标项宽度。Android 和 PWA 都尊重系统减少动画设置。实现见 [Android 底栏](../android/app/src/main/java/app/chompass/ui/navigation/BottomNavBar.kt) 和 [PWA 底栏](../web/app/src/app.js)。

健身页首屏显示当前计划、每周训练天数和单次时长。选择自然周中的实际日期查看训练或恢复安排，支持翻阅过去周。已完成日期独立存入 Android DataStore 或 PWA IndexedDB，历史日期下显示「已练不欠」，可撤销。训练日和时长在页内保存，修改完整内容、暂停和恢复仍可进入 Luli 确认流程。新增计划按训练次序分出热身、力量、放松与一句提示，旧计划保留已确认的训练内容。Luli 在当天训练卡内用小头像和一句提示呈现。个人信息位于底部，饮食目标继续由今日摄入读取。完成记录为客户端本地数据。

健身页的确认饮食安排以固定高度的「饮食建议」卡片呈现，最多显示四句短建议。「查看更多」直接进入 Luli 对话并携带饮食咨询意图，训练和营养计划上下文由对话读取。Android 使用 CoachRequests，PWA 使用 request=meal-advice。


## 健身计划个人数据与周趋势（2026-12-09）

底部个人信息卡展示体重、体脂率、身高与年龄，可切换体重/体脂率曲线、翻阅过去的自然周。以设备本地日期合并同日测量，采用最后一次读数。周差值使用所选周和前一周各自最后一次读数，只有两周都存在测量才展示差值。档案与 Luli 已确认资料可补充指标卡，曲线只使用有日期的测量记录。参见 [Android 个人信息卡](../android/app/src/main/java/app/chompass/ui/home/FitnessProfileCard.kt) 和 [PWA 个人信息卡](../web/app/src/components/fitness-profile.js)。

体重和体脂率各有迷你曲线与周差值，点击切换下方周趋势。切换周或指标后默认定位该周最后一次测量。拖动曲线或点击有记录的日期会联动游标与读数，身高、年龄收在趋势下方。游标交互参考 [Vico](https://github.com/patrykandpatrick/vico)，使用两端现有绘图接口实现。

## 新用户入门健身计划（2026-12-08）

首次完成欢迎流程时，Android 与 PWA 在欢迎状态的同一笔本地事务中保存默认健身计划。默认周一、三、五，每次 20 分钟，包含轻量徒手训练，无预设营养目标。已有计划在欢迎流程中继续使用。健身页的编辑表单可直接修改当前计划的名称、训练内容、日期和时长，并保留饮食安排和完成记录。实现见 [Android 偏好存储](../android/app/src/main/java/app/chompass/data/PreferencesStoreProfile.kt) 与 [PWA 偏好存储](../web/app/src/lib/db.js)。

## 原子写入、计划基线与离线资源（2026-12-12）

PWA IndexedDB v11 将十二类可同步业务集合的记录、逐实体修订、集合与同步 epoch、操作回执放入同一写事务。修订使用 [kind, entityId] 复合主键，升级事务迁入 v10 修订并记录补录数量。食品批量操作、目标日志集合替换、同步快照与远端合并接入事务入口。实现见 [事务执行器](../web/app/src/lib/sync-storage.js)、[业务 facade](../web/app/src/lib/db.js) 和 [IndexedDB 包装](../web/app/vendor/idb.js)。

Android 与 PWA 在现有本地事务中维护正式计划及档案版本。Luli 生成草案前捕获版本和内容基线，确认时比较基线、消费草案并记录幂等回执。旧草案和基线过期草案经重新预览后确认。实现见 [Android 计划存储](../android/app/src/main/java/app/chompass/data/PreferencesStoreProfile.kt) 和 [PWA 计划确认](../web/app/src/lib/coach-plan.js)。

Android 修订映射的读取和更新共同进入 DataStore edit，离线修改也登记修订并递增 syncEpoch。双端 WebDAV 每轮重新 GET、合并、条件 PUT，最多三轮。404 使用 create-only，已有资源使用当前强 ETag。弱或缺失验证器、连续冲突和上传期间新变化保存待同步状态。跨 kind 同 UUID 修订与其他集合的全量同步协调仍待后续存储迁移。实现见 [Android 修订存储](../android/app/src/main/java/app/chompass/data/PreferencesStoreSync.kt)、[Android 同步](../android/app/src/main/java/app/chompass/sync/SyncRepository.kt) 和 [PWA 同步](../web/app/src/lib/sync.js)。

Android 记餐持久化采用同路径共享写锁、月文件缓存与提交通知。写文件前将完整命令持久化到 DataStore，随后幂等应用月文件、重建日汇总，在最后一次 edit 共同提交修订、草稿和日志消费。所有记餐 facade 读写先恢复 pending command，未知或损坏命令保留并报告失败。同步从锁内导出记录与修订，并保护导出后发生的本地增删改。照片传输使用窄字段更新，远端应用在同一写锁内合并最新本地照片路径。JVM 故障注入覆盖六个持久化阶段、关闭重开 DataStore 和冷缓存、取消写入及持续订阅。设备进程终止、突然断电与其他集合的整库清空并发仍需专项验证。实现见 [可重放命令](../android/app/src/main/java/app/chompass/data/FoodPersistence.kt)、[记餐 facade](../android/app/src/main/java/app/chompass/data/PreferencesStoreFood.kt) 和 [恢复回归](../android/app/src/test/java/app/chompass/data/FoodWriteRecoveryTest.kt)。

PWA 离线清单由 TypeScript AST 遍历模块依赖并纳入 HTML、CSS、语言包和显式 WASM 入口。Service Worker 校验资源摘要后标记就绪，沿用用户触发更新流程。按 buildId 归档发布资源和活跃旧标签页保留策略属于后续发布批次。生成与验证命令见 [Web 开发说明](../web/README.md)。[统一专项验证入口](../scripts/verify.py) 记录源码指纹、工具版本、逐步结果及日志。

## Luli 本地聊天与恢复（2026-12-12）

Android 的 [ChatRepository](../android/app/src/main/java/app/chompass/data/ChatRepository.kt) 与旧 PreferencesStore 聊天接口共用 [Room v1](../android/app/src/main/java/app/chompass/data/ChatDatabase.kt)。[迁移入口](../android/app/src/main/java/app/chompass/data/ChatStore.kt) 在首次访问时先恢复未完成的清空操作，再将旧 JSON 写为可校验快照，按 100 条事务续传。回读核对消息、来源指纹和附件后激活数据库并移除旧键。消息按会话内序号分页，每页 40 条。恢复或清空会更换会话版本，使旧游标、待写入回复和恢复预览失效。模型读取最近 20 条中的同一记忆上下文，过滤当前输入、本地来源和缩略图。

缩略图按 SHA-256 去重并分为 128 KiB 数据块。[独立聊天归档](../android/app/src/main/java/app/chompass/data/ChatArchive.kt) 包含版本、来源提交、时间、消息和缩略图，[数据设置](../android/app/src/main/java/app/chompass/ui/settings/ChatArchiveSection.kt) 提供导出与确认覆盖恢复。迁移快照保留至清空，后续新写入以当前 Room 和新导出为准。计划与消息的联合提交从 Room v2 起生效。

PWA 在 [IndexedDB 聊天入口](../web/app/src/lib/db.js) 持久化旧消息补齐的 ID，追加时在事务内合并最新记录，保留最近 40 条。[计划草案](../web/app/src/lib/coach-plan.js) 与对应模型回复在同一事务内检查输入消息和计划基线并写入。双端聊天均为客户端本地数据。

## 计划与档案的权威数据源（2026-12-12）

Android [Room v2](../android/app/schemas/app.chompass.data.ChatDatabase/2.json) 将个人档案、引导、草案、计划、版本、回执和打卡共同迁移。[PlanStore](../android/app/src/main/java/app/chompass/data/PlanStore.kt) 首次读取时校验旧源私有快照与事务回读结果，激活后移除偏好旧键。设置可单独导出及恢复计划归档，恢复使未确认的旧预览失效。[PlanRepository](../android/app/src/main/java/app/chompass/data/PlanRepository.kt) 与聊天共用一个数据库事务，草案与模型回复、正式计划与确认回执分别共同提交。DataStore 与 Room 按实际文件路径复用。

PWA [IndexedDB v12](../web/app/src/lib/db.js) 以 planRevisions 和 sessionCompletions 保存历史，同一事务提交确认及聊天回执。[Android](../android/app/src/main/java/app/chompass/data/PlanHistory.kt) 与 [Web](../web/app/src/features/fitness/history.js) 都按本地日历左闭右开区间解析计划。临时训练从今天起替换既有临时安排，到期恢复查询日有效的长期版本。打卡保留完成时的训练版本，撤销保留时间。旧日期打卡保留未知时区与未知处方，缺少历史依据的日期不计入应练分母。

## 记餐持久化与健康同步（2026-12-12）

[Room v3](../android/app/schemas/app.chompass.data.ChatDatabase/3.json) 接管记餐行、日汇总、输入与分析草稿、按 kind 和实体 ID 区分的修订、待处理营养镜像。已有月文件在首次访问时按月核对哈希并导入，保留为切换前来源。[迁移](../android/app/src/main/java/app/chompass/data/FoodMigration.kt) 保存包含旧偏好和文件摘要的私有快照，损坏来源阻止激活。旧日志和清空命令继续通过 [FoodPersistence](../android/app/src/main/java/app/chompass/data/FoodPersistence.kt) 恢复。普通写入在 [FoodStore](../android/app/src/main/java/app/chompass/data/FoodStore.kt) 的一个数据库事务中更新涉及的日期和修订，最后操作标识用于处理 Room 完成后日志未消费的中断。

[NutritionHealthRetry](../android/app/src/main/java/app/chompass/data/NutritionHealthRetry.kt) 共用进程内投递锁，外部调用期间允许本地编辑，按任务标识确认，保留更新和删除任务。数据设置的[记餐 ZIP](../android/app/src/main/java/app/chompass/data/FoodArchive.kt) 保存记餐、可用图片、草稿、对应修订和待处理操作。恢复前后核对归档、预览版本和队列，按内容哈希安装图片，事务中重建日汇总。未引用的图片由既有清理入口回收。

## Luli 证据与离线版本（2026-12-12）

[Room v4](../android/app/src/main/java/app/chompass/data/CoachEvidence.kt) 与 [IndexedDB v14](../web/app/src/lib/db.js) 保存用户标记的自然日完整度和最近 100 个请求的来源、依赖及预算。历史天默认未知，零热量与空白分开计算，预记餐排除，未记录日按部分记录解释。[双端样例](../testdata/parity/coach_memory/evidence.json) 约定本地自然周、滚动七天、跨年和夏令时。发送、工具返回与计划确认检查生成依赖，设置中的请求诊断只导出编号、时间、计数和预算。网页端的[Luli 备份](../web/app/src/features/settings/luli-archive.js) 在独立事务内恢复计划、个人档案、打卡、聊天、记忆和完整度，恢复后需重新预览草案。

[PWA 构建](../web/build-release.mjs) 用源码提交、清单、构建器及 worker 生成版本路径，入口与已安装应用共用根作用域。[发布脚本](../scripts/deploy_pages.sh) 从上次成功发布的本地快照或 PAGES_PREVIOUS_APP 读取前版，保留前版静态资源。[离线测试](../tools/ui-tests/release-browser.mjs) 同时运行两个版本的窗口，覆盖断网后懒加载。

## Web 文件导入与撤销（2026-12-12）

IndexedDB v10 及更早版本升级时，在同一升级事务内按各集合主键每页读取 512 行。日期日记按日期键移除已删除行、按稳定 UUID 写修订。

设置页的[数据文件工作流](../web/app/src/features/settings/data-files.js) 将日记、尚未写过的日期笔记、未跟踪标记或四类身体指标交给 [importRecords](../web/app/src/lib/sync-storage.js)，在一个 IndexedDB 事务内维护业务记录、修订和回执。身体指标 JSON 按是否有体成分行选择 1.0 或 1.1。日期范围导出以本地自然日为准。[删除撤销](../web/app/src/features/diary/meal-actions.js) 只恢复该次删除对应的版本。

## 集合同步与记忆恢复（2026-12-12）

Android [集合写入](../android/app/src/main/java/app/chompass/data/SyncCollections.kt) 在同一目录下共用月桶缓存与集合锁，先取集合锁，再取记餐锁。月桶、食谱、收藏和目标日记通过存储层更新修订。导入与 WebDAV 在锁外合并，再复核快照 epoch，最多三次。照片回写核对原图和引用。[写入日志 v2](../android/app/src/main/java/app/chompass/data/CollectionWrite.kt) 在写文件前持久化八类月集合及收藏、食谱、目标日记的变更与对应修订。同步合并复用同一条命令。首次收集集合、获取集合锁或读取日记时，先按绝对值重放集合，再以操作号去重 Room 事务，最后清除日志。旧的 v1 日记命令继续可读。独立 Flow 可能先后刷新。Luli 确认记餐、体重、饮水时按集合、日记、计划的顺序取得写锁，在提交前[检查生成依赖](../android/app/src/main/java/app/chompass/data/CoachEvidence.kt)。

数据设置支持独立的 [Luli 记忆归档](../android/app/src/main/java/app/chompass/data/MemoryArchive.kt)。格式 1 保存 v1/v2 记录、记忆开关和最近 128 个操作编号，恢复确认比较预览时的本地状态，递增修订以使旧提案失效。完整度跟随记餐 ZIP；请求清单单独提供精简诊断导出。

## 按日训练任务与限时饮食（2026-12-12）

[Android](../android/feature/fitness/src/main/kotlin/app/chompass/data/TrainingDay.kt) 和 [Web](../web/app/src/domain/queries/training-day.js) 只重放查询日期适用的不可变计划版本，以日期和触发版本生成稳定任务编号，推导取消时间、前任任务和当时处方。暂停后恢复同一临时训练也会生成新编号。Room v5 与 Web 完成证据保留 sessionId，撤销后重算，存量打卡仍可按原计划版本读取。无版本的旧日期保留未知计划。周视图与 Luli 使用同一解析器。[共享样例](../testdata/parity/coach_memory/training-day.json)

临时饮食以独立的 nutrition 版本叠加到生效计划上，确认时写记录与回执，长期档案及训练沿用原值。今日摄入优先解析选中日的临时目标，截止日含当天。新临时安排仅替换同类覆盖，结束后取届时的长期基线。

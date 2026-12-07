# 舟舟图片输入修复

用户反馈：截图中图片输入区域过大，按钮位于胶囊裁切边缘，选择图片后缺少反馈。范围为 Android 与 PWA 输入、附件和发送路径。

## 修改

- 圆角卡片替代可随高度膨胀的胶囊；52px/dp 独立缩略图、简短提示、移除按钮；加号菜单提供相册和拍照。发送按钮保持完整点击范围。
- Android 异步读取和压缩图片，Web 在选择时完成准备和预览。纯图片发送自动补充请求文字，无需再点击预览或填写文字。
- 加载/发送时禁用重复操作；读取错误有提示，网络错误保留草稿与附件，重试避免重复追加同一条用户消息。
- Web 组件重绘不丢附件，连接 Key 不残留在普通聊天草稿；缓存升为 v37。
- 类型检查同时修正原有 WeightForecast JSDoc 的 `typeof import` 注解，不改变预测逻辑。

## 验证范围

- Web 全部 578 项单元测试通过；TypeScript 检查通过。
- `tools/ui-tests/coach-photo-browser.mjs` 以临时 Chrome 和模拟百炼接口验证：选图预览、纯图片请求包含 JPEG、图文发送、加载中禁用、错误保留、重试去重、坏图片提示、移除和重选、重绘保留、320/390px 发送按钮范围。
- Android `CoachComposerTest` 3 项、`CoachPhotoRequestTest` 1 项、`CoachPlanningTest` 5 项；覆盖小屏与放大字体下按钮范围、纯图片点击、错误提示后重试、加载禁用、相册/相机入口、读取限额、图片请求内容及原计划确认流程。
- 测试模型返回均为模拟；未使用用户 Key，未验证真实百炼模型识图质量。未连接 Android 真机，不能替代实际厂商相册/相机验收。

## 保存

- 本地修复分支位于 `../chompass-local/github/haohao-chifan`，名为 `fix/zhouzhou-photo-composer`；`3a047a0` 保存本次修改前的最新项目基线。本次未推送远程。
- 修改前源码：`../chompass-local/rollback/好好吃饭-图片输入修复前-20261207.zip`。
- 修改后源码：`../chompass-local/rollback/好好吃饭-图片输入修复完成-20261207.zip`。
- APK：`../chompass-local/apk/好好吃饭-6.3.1-图片输入修复-2026-12-07-universal-debug.apk`，同时放到桌面 `Chompass APK` 文件夹；校验值见同目录 `.apk.sha256`。

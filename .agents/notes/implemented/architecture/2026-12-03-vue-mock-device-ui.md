# Agent 笔记：独立 Vue 设备页的模拟适配层

状态：已实现

## 先说结论

普通浏览器离线 mock 模式在仓库中保持独立的 `frontend/` 目录，继承 Dusk 的设计语言，使用 Vue 3 + TypeScript + Vite。设备管理经由纯内存 adapter（适配层）执行，离线预览不会访问实际设备、监听端口或调用 PC/Android 核心；刷新页面恢复示例数据。

## 问题

RatDesk 的设备管理界面与原生控制流程共处在 `pc/ratdesk.py`。在重做界面时，视觉与交互验收不应依赖正在运行的被控端、密码、系统权限或远程会话。

## 决策

- Vue 管理主机簿、选择、搜索、在线筛选、模拟连接和断开；适配层持有独立快照，最多允许一条模拟活动连接，离线与活动设备具有明确限制。
- 保留直连和中继字段作为展示数据，不读取或收集真实密码；远程操作保持禁用态预览；本机共享可模拟启停而不启动服务。
- 内部离线 QA 产物为 `frontend/dist/preview.html`，构建时内联 JS/CSS，以 file:// 直接打开即可验证 mock；正式交付入口是已验证的 Windows 原生 RatDesk.exe。
- 只复用 Dusk 主题、i18n、导航和 UI 组件；现有 Python 单文件与 Android 协议保持不变。

### 正确做法

- 在 `frontend/src/adapter.ts` 中修改 mock 规则，通过快照通知页面状态。
- 用虚构设备及保留测试地址验证 UI。

### 不要这样做

- 不在 Vue 表单或 adapter 中创建 socket、执行系统命令或者写入真实凭据。
- 不为了验证界面启动 RatDesk 原生 GUI、被控端或中继。

## 考虑过的备选方案

### 直接修改 Tkinter 主题

改动量较少，但与用户要求的 Vue/Dusk 组件目标不符。

### 第一轮连接真实 Python 进程

可以获得实时状态，但会同时引入凭据、连接生命周期和宿主权限边界，此 Note 的离线模式只用于 mock 验收，真实主机簿边界另见 2026-12-03-native-hostbook-boundary.md。

## 后果

- 收益：可离线启动且可重复测试，界面与现有远控核心互不干扰。
- 代价：在线状态、连接和能力均是模拟；浏览器刷新不持久化。
- 需要重新评估的触发条件：另行授权的实际宿主桥接和会话生命周期设计。

## 验证

- 在 `frontend/` 执行 `npm run build`、`npm test`、`npm run test:ui`（UI 点测打开实际离线 HTML）。
- `node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs`。

## 适用范围

- `frontend/src/adapter.ts`
- `frontend/src/App.vue`
- `frontend/scripts/offline.mjs`
- `frontend/tests/`

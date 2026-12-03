# 开发日志：Vue 真实主机簿管理拆分

- **日期**：2026-12-03
- **进度**：真实设备管理与本地开发入口完成，Tauri 原生构建受本机工具权限阻塞。

## 原始 Tkinter 边界拆解

| 代码区域 | 界面责任 | 本轮迁移 |
| --- | --- | --- |
| `App._build` / `_refresh_hosts` / `_on_tree_select` | 主机簿、选中、连接状态与导航 | Vue 设备页、状态管理 |
| `_edit_host` / `_del_host` / `HostStore` | 设备元数据与持久化 | Vue 表单 + 原 hosts.json 兼容本地 IPC |
| `_connect_selected` / `_do_connect` / `_on_connected` / `_disconnect` | 认证、证书信任、会话与对端能力 | 保留原生窗口；Vue 仅预选交接 |
| `_act_desktop` / `_ds_present` / `_close_desktop` 等 | Win32/X11 画面与键鼠、文件等会话功能 | 保留原实现与用户确认 |
| `_toggle_server` / `_serve_thread` / `_refresh_server_card` | 本机被控端生命周期 | 保留原生窗口，Vue 不启动服务 |

## 改动

- 新增 Vue 组件与 composable，真实 desktop adapter 和本地开发入口。
- `pc/ratdesk.py` 增加严格、原子、版本校验的 hostbook IPC；复用原生主机簿锁，保护旧凭据并仅投影元数据；原生 GUI 可按名称预选。
- 新增 Tauri 2 宿主源码和本地 Edge 运行脚本。
- 新增 Python 主机簿测试、TS desktop adapter 测试和 Edge/Python 真实文件集成测试。

## 实际验证

- Python 语法检查与 5 项主机簿测试：通过。
- Vue 类型检查及 Vite build：通过，生成离线 HTML。
- TS 单元测试：5 项通过。
- Edge mock UI 点测：通过；桌面模式真实 Python stdio / 临时 hosts.json 点测：通过（添加、重新打开、改名、删除、状态未知、凭据不可见，未发 HTTP 请求）。
- Tauri Cargo build：未通过。实际 Rust 1.100 工具链可运行，但 Cargo 无法创建/写入 RatDesk 的 Cargo.lock（Windows OS error 5）。直接读写检查可成功，重复构建与独立锁文件生成仍报同错；未改系统权限，也未生成或运行未经验证的原生 exe。
- 未执行真实会话、被控服务、Android 构建或协议联调：本轮未改变对应功能，且不对真实设备执行操作。

## 原生应用交付与视觉一致性修正

用户明确要求交付原生应用，而不是 HTML 浏览器页面。Cargo 最小无依赖工程也无法生成锁文件，证明当前环境的 Rust 构建工具存在系统级访问拒绝。改用 Windows 原生 WinForms/WebView2 宿主（保留 Tauri 源码），同一套 Vue 资源、Python IPC 和真实主机簿，发布入口为 RatDesk.exe。实际原生应用构建与隔离自测均通过；已移除用户面向的浏览器启动器。

用户随后指出原生界面与最早确认的 HTML 版不一致：曾将圆形 DockToggle 替换为矩形按钮，并将仅在线开关替换为刷新。现恢复同一 UI 结构及浅色配色；原生数据仍真实显示未检测状态，刷新为次级图标。原生自测使用与原 HTML 示例同名的四个隔离设备作对照，不写真实数据。
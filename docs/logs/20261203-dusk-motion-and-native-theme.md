# 开发日志：Dusk 视觉对齐与原生窗口暗色主题

- **日期**：2026-12-03
- **结果**：Windows 原生应用 v0.2.1 已构建并实际窗口自测通过。

## 对照 Dusk 实际代码

| Dusk 参考 | RatDesk 落地 |
| --- | --- |
| `src-tauri/src/native.rs::apply_window_palette`、`main.rs` 的 ThemeChanged / Focused | `frontend/native/WindowPalette.cs`：同样的 DWM 20/35/36/34 属性、背景 #111113、文字 #f4f4f5、取消独立边框；句柄建立和窗口激活时重应用。 |
| `src/style.css` 深色 CSS 变量 | 原值沿用，原生 WebView2 强制深色，窗体和 WebView 默认背景同色。 |
| `App.vue` 导航滑块、page/status-text/notice 过渡 | 保留实际 Vue Transition 和 310ms 弹性高亮；设备选择使用同一曲线的移动高亮，列表使用创建/移除/移动过渡。 |
| `DockToggle.vue` 的 motion-v spring、距离映射、AnimatePresence | 沿用实际组件，只替换成插拔图标和 RatDesk 语义；不伪造原生连接状态。 |
| `SettingSwitch.vue` Reka 开关、`DisplayPanel.vue` delay-reveal | 保留 Reka；设备编辑直连/中继字段使用相同 CSS Grid 伸缩，隐藏输入禁用且 inert；对话框沿用 Dusk page 曲线。 |
| `i18n.ts` 语言渐变与文案标记 | 补齐页面文案指令；实际桌面模式仅持久化语言偏好，不保存主机密码到 WebView。 |
| Dusk 图标风格 | 原创鼠形 SVG；输出 16、24、32、48、64、128、256px ICO，原生 EXE 和可选 Tauri 使用一致资产。 |

## 验证

- 新增 `frontend/tests/motion.mjs`：实际观察 navigation、page、语言滑块、列表高亮、status-text、delay-reveal 的 transitionrun，以及 DockToggle 36→50px 以上的弹簧几何；通过。
- 原生 `RatDesk.exe --self-test`：暗色 CSS 验证、真实窗口导航 transitionrun、Dock 弹簧、隔离主机簿保存；退出码 0，nativeMotion 为 navigation-and-dock-verified。
- DWM 四次 Set 全部 HRESULT 0；暗色模式 readback = 1，其余颜色属性在本机不能 Get（E_INVALIDARG），使用实际原生窗框截图确认颜色。原生窗口图为发布目录 native-window-dark.png。
- 前端原有 UI、实际文件落盘、语言重载、5 项 TS 测试通过。未实际连接主机。
- 可选 Tauri 源码同步深色及调色事件，但之前 Cargo 访问拒绝仍未解决，不冒充 Tauri 二进制。

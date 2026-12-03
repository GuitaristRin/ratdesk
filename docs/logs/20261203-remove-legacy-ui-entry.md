# 开发日志：去除旧界面入口与文案精简

- **日期**：2026-12-03
- **结果**：原生 Windows 0.2.2 已构建并通过实际窗口自测。

## 改动

- App.vue、DevicePage.vue、DeviceEditor.vue、SharePage.vue、SettingsPage.vue、style.css、双语字典：删除侧栏品牌说明、原生窗口交接入口、重复说明、活动占位与工作模式；保留必要状态、校验及修改目标清除密码提示。共享页面支持独立 mock 启停，真实会话能力未接通时禁用。
- desktopAdapter.ts、adapter.ts、types.ts、useDeviceBook.ts：设备与共享状态由新界面管理。真实主机簿保持 stdio CRUD；mock 不接触真实网络或凭据。
- native/Program.cs、HostBridge.cs、src-tauri/src/main.rs、scripts/local-host.mjs：删除旧 GUI 启动命令、事件及 IPC；Python 删除此前为交接新增的 --select-host 参数，未移除上游独立 CLI 或网络核心。
- assets/ratdesk.svg、ratdesk.ico、ratdesk.png、src-tauri 图标：原创正面圆脸鼠，大圆耳朵、圆眼睛、钝圆下巴与小鼻子；七档分辨率 ICO 同步进实际 exe。
- tests：断言不存在旧 GUI 入口，直接提交旧 IPC 也被拒绝；验证 mock 启停共享及无效端口、真实设备簿重载、窄窗和动画。

## 已执行验证

- node scripts/generate-icon.mjs：已生成七分辨率图标，实际检查 256px 图及原生窗口标题栏。
- node scripts/build-native.mjs：通过，发布 RatDesk.exe 0.2.2；有既有 MSB3277 WindowsBase 版本警告。
- node scripts/offline.mjs、node --experimental-strip-types --test tests/*.test.ts：通过，6 项。
- node tests/preview.mjs、node tests/desktop-preview.mjs、node tests/motion.mjs：全部通过；无外部请求、无页面错误，验证设备 CRUD、过滤、模拟连接/断开、共享启停、语言与 390px 布局。
- RatDesk.exe --self-test：退出码 0，stage 为 native-window-hostbook-no-legacy-ipc-and-dwm，nativeMotion 为 navigation-and-dock-verified，DWM 四次 Set HRESULT 0。只使用虚构临时主机簿，旧 IPC 返回 unsupported。
- 同尺寸实际原生窗口前后截图：.artifacts/ratdesk-ui/before-cleanup-native-window-dark.png 与 frontend/native/publish/native-window-dark.png。

## 未完成及边界

真实远程会话和本机分享服务尚未迁移到 Vue；实际桌面按钮禁用，不伪造已连接或启动，不自动探测和监听。未运行真实远控、Android 构建或可选 Tauri 构建；本轮只改前端及宿主 IPC，不改变协议；此前 Cargo.lock 写入受限。没有提交或推送。

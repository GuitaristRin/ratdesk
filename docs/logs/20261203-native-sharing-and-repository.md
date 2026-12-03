# 开发日志：本机共享生命周期与关于页仓库链接

- **日期**：2026-12-03
- **版本**：Windows 原生 0.2.3

## 改动

- pc/ratdesk.py：新增 ui-share 标准输入管道模式及 serve 的就绪回调；复用原 TLS、密码认证、协议与端口独占。只在主动启动后运行，父进程关闭管道停止。不修改远控协议、自动探测、中继、UPnP 或防火墙。
- frontend/native/ShareBridge.cs、Program.cs：只允许 status/start/stop；随机 96 位临时密码经管道传递，不进入命令行和持久化存储。就绪后才显示运行；停止等待子进程结束，异常退出刷新状态，窗口关闭停止自己的服务。
- SharePage.vue、useDeviceBook.ts、desktopAdapter.ts、adapter.ts、types.ts：共享与控制端能力分离。真实接口显示 IP、ID、端口、临时密码（默认遮蔽、显示、复制），支持启停及端口冲突提示。
- SettingsPage.vue：关于页显示当前版本和实际 Git origin 仓库，链接通过固定 URL 的宿主接口在系统浏览器打开。WebView 外部导航仍受限。
- src-tauri：仅同步固定仓库链接与版本；未构建，分享能力仍禁用。

## 验证

- python -m py_compile pc/ratdesk.py，通过。
- python -B -m unittest discover -s pc/tests -p "test_ui_*.py" -v：6 项全通过。测试隔离 HOME，只使用回环端口，验证端口冲突、真实监听、EOF 退出和端口释放，没有连接或控制任何设备。
- node scripts/build-native.mjs、node scripts/offline.mjs：通过，原生 exe 0.2.3；既有 MSB3277 WindowsBase 警告。
- node --experimental-strip-types --test tests/*.test.ts：7 项通过。
- node tests/preview.mjs、node tests/desktop-preview.mjs、node tests/motion.mjs：通过；验证共享 UI、固定仓库链接、设备簿与动画，无外部网页请求。
- 原生 RatDesk.exe --self-test：通过，stage 为 native-window-hostbook-loopback-share-repository-and-dwm，真实共享进程仅绑定 127.0.0.1，启动就绪、临时密码显示、停止清除状态；未打开真实网页或远端会话。原生共享页截图 native-share.png。

## 边界

未测试跨设备网络连接、Windows 防火墙通行情况或客户端真实控制会话；可选 Tauri 与 Android 未构建。正常新版启动默认关闭共享，由用户自行启用。未提交或推送。

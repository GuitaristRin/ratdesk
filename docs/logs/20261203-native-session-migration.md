# 开发日志：完整 Windows 原生控制端迁移

- 日期：2026-12-03
- 分支：feat/vue-desktop-refactor
- 构建入口：frontend/native/publish/RatDesk.exe

## 改动与交付

- 解决诊断时发现的控制端未接入问题：新增 pc/ui_session.py、frontend/native/SessionBridge.cs，复用原 Cli、DesktopSession 与 PROTO_VER=2，正常连接/断开、显式在线探测、首次 TLS 指纹确认、已有指纹变化拒绝及可选 DPAPI 密码记忆。
- ConnectDialog.vue、RemotePanel.vue、RemoteDesktop.vue：新 Dusk 风格连接对话框、文件管理（目录、上传/下载、断点续传、进度和取消、删除确认、拖放）、命令行、双向测速、剪贴板、截图、系统信息、WoL。远程桌面复用原增量解码并提供 Canvas、窗口适配、质量/显示器、仅查看与显式键鼠、全屏、重同步。
- ShareBridge.cs、SharePage.vue、pc/ratdesk.py：本机共享就绪与认证事件、自定义或随机密码、显式中继及注册状态；不自动映射端口或修改防火墙。保留原协议与独立兼容 CLI，从新应用不打开旧 GUI。
- 完整真实会话、文件选择和剪贴板由本窗口所有的隐藏后端/原生宿主处理；关闭窗口仅结束其子进程；主机簿保留，测试数据与实际数据隔离。
- README、架构笔记和截图同步更新。

## 真实验证

| 检查 | 结果 |
| --- | --- |
| PC UI 测试，python -B -X utf8 -m unittest discover -s pc/tests -p "test_ui_*.py" -v | 9 项通过；真实回环直连、TOFU、认证拒绝、连接断开、文件夹/上传下载/删除/进度、测速、真实回环中继；合成画面与输入门限、工具分派 |
| npm test | 7 项通过 |
| node tests/remote-preview.mjs | 通过；完整新 UI 九项工具、指纹确认、拖放、Canvas 画面/输入门限、共享中继及 940/390px 布局 |
| node tests/preview.mjs、node tests/desktop-preview.mjs、node tests/motion.mjs | 通过；原设备、主机簿、共享、复制显隐、搜索框焦点及 Dusk 动效 |
| node scripts/build-native.mjs；正式 RatDesk.exe --self-test | 通过；真实原生窗口、隔离本机共享认证、新 Vue 连接对话框、系统信息、正常断开、设备持久化、DWM、旧 IPC 拒绝。存在既有 WindowsBase 构建警告 |
| 用户明确授权的真实保存设备 | TCP/TLS 1.3、RatDesk v1.18 密码认证成功；新版适配器仅在内存接收/解码首帧 1280×800 后关闭画面和控制会话 |

真实目标诊断未保存/展示画面、未发送键鼠输入或执行远端命令、文件及剪贴板操作。公网实际中继、长时帧率/延迟、真实 Windows 拖放手势与原生选择器操作、真实目标其他工具及 Android 构建未专项测试，不能视为全部实机性能认证。无真实密码、地址、指纹、对端身份或画面写入仓库。

本轮只完成本地源代码、构建与验证，未执行 commit/push。

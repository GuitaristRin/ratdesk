# 开发日志：设备列表直达远程桌面

- 日期：2026-12-03

修复连接与画面入口分离导致认证成功后没有打开远程桌面的交互问题。真实桌面模式单击设备行直接选中设备并打开认证对话框；密码及首次 TLS 指纹验证成功后自动打开远程桌面，默认仅查看；已连接设备单击重新打开画面、不重复认证。取消认证保留当前选择，关闭画面不结束控制连接，编辑/删除/手动断开等原行为保留。不改变网络协议，也不对不能打开桌面的设备强行发起画面请求。

涉及 ConnectDialog.vue、DevicePage.vue、原生 SessionBridge/Program 自测与完整 UI 测试；原生自测禁止采集实际本机画面，浏览器夹具使用合成像素验证自动呈现。

- 类型检查、Vite 和 .NET native staged 构建：通过（已有 WindowsBase 版本警告）。
- npm test：7 项通过。
- node tests/remote-preview.mjs：通过；单击直达、取消、首次指纹确认、自动打开与合成画面、关闭并重新打开、完整九项操作。
- node tests/preview.mjs、desktop-preview.mjs、motion.mjs：通过。
- staged RatDesk.exe --self-test：通过；真实原生窗口验证隔离回环认证后自动显示工作区及再次进入。
- 未再次访问真实远端，未提交或推送。

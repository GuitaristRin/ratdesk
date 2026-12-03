# 开发日志：共享链路与远端认证排障

- 日期：2026-12-03
- 当前分支：feat/vue-desktop-refactor

## 排障结论

- 实际已保存的目标设备可进行 TCP 直连和 TLS 1.3 握手，首次指纹尚未固定；仅本次隔离诊断临时信任。原 RatDesk 客户端使用用户提供的连接密码完成 PROTO_VER=2 认证及 BYE 正常退出，远端为 v1.18。未执行远程桌面、文件、命令或剪贴板操作；不记录地址、密码、指纹及对端身份数据。
- 排查时本机原生窗口可响应，但默认端口无监听、无共享子进程；真实 Python 3.14 可用、已有 TLS 证书与私钥可正常加载、该解释器已有专用及公用网络入站允许规则。未改防火墙，也未自动启动实际共享。
- 新原生桌面控制端的 sessionAvailable 仍为 false；这是无法从新版 UI 主动发起连接的直接原因。控制端实际会话/远程操作尚未接入，不能把独立核心认证通过当作前端远程控制完成。

## 改动

- pc/ratdesk.py、frontend/native/ShareBridge.cs：监听就绪后只通过本地 stdio 传递脱敏认证事件及已认证控制会话数，区分密码拒绝、协议版本不一致、认证锁定和服务异常退出；启动错误细化为 Python、核心文件、TLS 证书、端口及超时。原 TLS、认证和网络协议保持不变。空解释器环境变量回退 PATH。
- frontend/src/components/SharePage.vue、types.ts、adapter.ts、useDeviceBook.ts、双语 locale 与样式：紧凑显示等待/已认证/拒绝状态及未启用中继提示，不误导仅凭 ID 连接。复制反馈隐藏状态文本固定在图标按钮内。
- pc/tests/test_ui_share.py、frontend/native/Program.cs 与桌面预览测试：真实隔离回环 TLS 认证成功/密码拒绝/协议版本拒绝/断开，原生宿主收到认证事件，窄窗口等待实际媒体查询布局后断言不溢出。

## 验证结果

- python -B -X utf8 -m unittest discover -s pc/tests -p "test_ui_*.py" -v：6 项通过。
- node scripts/build-native.mjs --staged：通过，存在既有 WindowsBase 版本冲突构建警告，未影响原生应用。
- npm test：7 项通过。
- RatDesk.exe --self-test：通过；只使用临时 HOME 和 127.0.0.1 随机端口，测试原生窗口实际启动、正确/错误密码、认证事件和停止；未设置 RATDESK_PYTHON 覆盖。
- node tests/desktop-preview.mjs、node tests/preview.mjs、node tests/motion.mjs：通过；桌面反馈、搜索/筛选、复制/显隐及 390px 窗口回归通过。
- 指定目标的真实只读连接诊断：通过，认证后发 BYE 退出。未验证真实远程桌面画面、输入及文件操作；当前新版控制端明确尚未迁移。

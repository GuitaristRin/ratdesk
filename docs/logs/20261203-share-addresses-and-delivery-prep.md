# 开发日志：共享地址整理和提交准备

- **日期**：2026-12-03
- **版本**：Windows 原生 0.2.4

## 改动

- native/NetworkAddressCatalog.cs：根据 Windows SDK GetIfEntry2 硬件标志、活动状态和 IPv4 网关对既有被控服务通告的地址排序。默认优先展示实际联网物理网卡，保留其他接口，不探测远端、不修改网卡或路由。无可识别硬件时保留候选地址。
- ShareBridge.cs、SharePage.vue、types.ts、style.css、双语字典：主地址单独显示网卡名，其他地址按名称折叠；每个地址支持复制，沿用 Dusk 展开动画。
- CopyButton.vue、SharePage.vue、DockToggle.vue：本机 IP 及密码复制成功后图标过渡为对勾和「已复制」，自动恢复；失败只显示错误。密码显隐的眼睛图标和进入内容有动效，隐藏立即替换为掩码输入。共享启停复用 Dusk 的圆形浮动 DockToggle 与实际弹簧曲线，播放/停止图标按状态切换。
- 归档此前未能构建的 Tauri 备选源码至本地忽略目录，删除正式代码的 Tauri 分支和 npm 依赖，更新锁文件、版本、图标生成与构建脚本；正式 Windows 入口保持 WinForms/WebView2。
- 统一忽略本地临时目录、凭据、环境配置和生成产物。更新计划、README 和架构笔记，保留源码、许可、测试和锁文件。

## 验证

- python -m py_compile pc/ratdesk.py 与 python -B -m unittest discover -s pc/tests -p "test_ui_*.py" -v：6 项通过。
- npm install --package-lock-only --ignore-scripts --offline、npm prune --offline：完成，锁文件无 Tauri 依赖。
- node scripts/build-native.mjs、node scripts/offline.mjs、node --experimental-strip-types --test tests/*.test.ts：构建成功，7 项通过；既有 MSB3277 WindowsBase 警告。
- 使用新原生程序集读取本机接口元数据：物理联网接口首位，四个虚拟接口保留；合成排序夹具通过。未记录实际 IP 或接口信息到仓库。
- RatDesk.exe --self-test：通过，真实回环监听启停、设备簿、网卡排序、仓库链接以及 DWM 和动效。只用隔离主目录，不访问外部主机。
- node tests/preview.mjs、node tests/desktop-preview.mjs、node tests/motion.mjs：通过；实际折叠/展开、设备增删、过滤、窄窗及动效。补充复制成功、失败、自动恢复、密码即时遮蔽、显示/隐藏内容动画、共享 DockToggle 实际弹簧尺寸和图标文字过渡；原生自测使用隔离剪贴板替身，不覆盖系统剪贴板。
- origin fetch/push 目标均为 flyingsprialrat/ratdesk，远端 main 与本地基线 72e2e59 一致。当前仅准备本地变更，尚未提交或推送。

## 边界

未测试跨设备连接或 Android 构建；未改变现有远控协议和认证。真实控制端尚未接入，不声称全功能迁移。

# RatDesk Vue 原生桌面应用

**交付入口是 Windows 原生应用 RatDesk.exe，不是普通浏览器页面。** 主界面由 Vue 3 + TypeScript + Vite 实现并嵌入 Windows WebView2 原生窗口，保持 Dusk 的深色视觉体系、DWM 窗框调色、实际组件与过渡动画。Python 核心和 Android 网络协议保持原实现。

## 本机打开

双击 `native/publish/RatDesk.exe`，或 `launch-desktop.cmd`。发布目录内的 DLL、web 与 core 文件是应用资源，请整体保留；需要本机已安装 .NET Desktop Runtime 9、WebView2 和 Python 3.8+。

构建需要 Node.js（已验证为 Node.js 24）、.NET SDK 9、WebView2 Runtime 和 Python 3.8+。在 frontend 下执行：

```powershell
npm ci
npm run desktop:build
```

如果已有共享会话运行，不要覆盖当前发布目录；可使用 `node scripts/build-native.mjs --staged` 在 `native/publish-next/` 单独构建，待共享停止后再正常构建。

正常启动读取当前用户真实 `~/.ratdesk/hosts.json`，通过本地标准输入输出（stdio）管理设备元数据。默认不监听网络端口，不自动探测、连接真实设备或启动被控服务。新桌面窗口不再启动原 Tkinter 界面。用户在本机共享页主动点击启动后，复用原 Python TLS 被控端监听指定端口；首次生成证书可能需要数秒。运行状态以监听成功为准，提供本机 IP、ID 与每次随机生成的临时密码（仅运行时显示、可复制）；IP 优先显示启用且有网关的物理网卡，其他监听地址按网卡名称折叠展示并支持复制，未对地址进行远端探测；仅将密码发给信任的人。停止或关闭窗口关闭该实例的子进程和网络会话，不自动映射公网端口或更改防火墙。远端控制客户端会话尚未接入；离线 mock 可验证连接/断开及共享启动/停止状态，不代表真实连接。若独立运行旧版导致主机簿被占用，拒绝并发写入。已保存设备的密码及中继密钥不进入 WebView；更换目标时清除旧密码，未探测设备显示未知。

可以设置环境变量 `RATDESK_PYTHON` 为可信 Python 解释器绝对路径，未设置时使用 PATH。

## 架构

- `src/App.vue`：Dusk 外壳及导航。
- `src/components/DevicePage.vue` / `DeviceEditor.vue` / `SharePage.vue` / `SettingsPage.vue`：拆分的页面与表单。
- `src/useDeviceBook.ts`：状态、选择、筛选、快照与错误。
- `src/adapter.ts`（mock）与 `src/desktopAdapter.ts`（真实主机簿）。
- `native/Program.cs`、`native/HostBridge.cs`、`native/ShareBridge.cs`：Windows 原生窗口和受限 WebView2 IPC，将编译后的 Vue 资源以虚拟本地主机映射到 WebView，不启动 HTTP 服务器；允许本地主机簿 list/add/update/remove、共享 status/start/stop、固定 GitHub 仓库链接；旧 GUI 启动方法及参数已删除。共享进程只接收端口和宿主随机密码，经 stdio 管道控制生命周期。
- `native/NetworkAddressCatalog.cs`：使用 Windows SDK 的 GetIfEntry2 硬件标记、活动状态与 IPv4 网关对服务已通告的地址排序，保留全部候选供折叠展示。只读取网卡元数据，不修改网络。
- 正式交付仅保留通过自测的 WinForms/WebView2 宿主；此前未成功构建的 Tauri 原型已从提交范围移出，保留于本地忽略的归档目录。
- `pc/ratdesk.py` 中 HostStore、hostbook_request、ui_hosts_main、ui_share_main：主机簿存储和现有 serve() 生命周期，不修改远控协议。原独立 CLI 入口保留，但 Vue 和原生宿主均不调用 gui。

## 测试

```powershell
npm run build
npm test
npm run test:ui
npm run test:desktop
npm run test:motion
```

普通离线 HTML 是自动化内部验证产物，不是交付入口。浏览器 QA 使用虚构数据，真实存储测试通过临时 HOME / USERPROFILE。因此不会访问或修改真实主机簿。

原生应用自测：

```powershell
$process = Start-Process -FilePath native/publish/RatDesk.exe -ArgumentList '--self-test' -PassThru
$process.WaitForExit(55000)
$process.ExitCode
```

仅使用隔离虚构主机簿，运行原生窗口完成 Vue 表单、实际文件持久化、旧 IPC 拒绝、固定仓库链接调用、真实被控端仅在 127.0.0.1 和临时端口启动/停止，以及截图后关闭。结果在发布目录的 `native-selftest.json`、`native-selftest.png`、`native-window-dark.png`（真实窗口含系统标题栏）。不会打开外部浏览器、对外共享或连接任何远端设备。

从仓库根执行：

```powershell
python -m py_compile pc/ratdesk.py
python -B -m unittest discover -s pc/tests -p "test_ui_*.py" -v
node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs
node .agents/skills/project-docs/scripts/check-docs-links.mjs
node .agents/skills/stable-tests/scripts/verify-test-stability.mjs
```

## 界面来源

Dusk（LoMoCatAp/Dusk）本机 main 参考提交 `9fa856d92bbc3cd116702f9ce4b88a1ced214885`：src/App.vue（导航、内容切换和状态布局）、src/style.css（配色、字号、间距、交互控件）、src/i18n.ts（语言过渡）、src/components/SettingSwitch.vue、src/components/DockToggle.vue。源许可见 `DUSK-LICENSE.txt`。Dusk 项目未修改。

新圆脸鼠形标志源在 assets/ratdesk.svg；可执行 npm run icon:generate 更新多分辨率 ICO。

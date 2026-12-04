<p align="center">
  <img src="frontend/assets/ratdesk.png" alt="RatDesk" width="96">
</p>
<h1 align="center">RatDesk</h1>
<p align="center">轻量、开源的远程桌面与设备管理工具</p>

<p align="center">
  <a href="#快速开始">快速开始</a> ·
  <a href="frontend/README.md">Windows 开发</a> ·
  <a href="pc/README.md">PC 核心</a> ·
  <a href="android/README.md">Android</a> ·
  <a href="LICENSE">MIT</a>
</p>

RatDesk 支持局域网直连及公网中继，提供远程桌面、文件传输、剪贴板互通等能力。PC 核心使用 Python 标准库，Android 控制端使用 Kotlin，Windows 新版原生应用采用 Vue 3、TypeScript 与 WebView2 原生窗口。

## Windows 桌面

![RatDesk Windows 深色管理界面（示例设备）](docs/images/windows-desktop.png)

*Windows 原生深色界面，截图使用隔离的示例设备。*

- **设备与连接** — 主机簿、手动在线探测、直连 IP / 中继 ID、TLS 指纹确认与真实连接/断开。
- **远程桌面** — 实时画面、仅查看与键鼠控制、画质、多显示器和全屏。
- **远程操作** — 文件管理与传输、命令行、测速、剪贴板、截图、系统信息与 WoL。
- **本机共享** — 一键启停被控端，展示本机 IP、ID、端口、连接密码及认证/中继状态。
- **网络地址** — 优先显示联网物理网卡，其他接口折叠查看，支持复制。
- **界面交互** — 深色主题、原生标题栏、圆形弹簧按钮、密码显隐与复制反馈，支持中英文。

> 新版 Windows 界面已接通真实控制端与被控端，复用原 RatDesk TLS/PROTO_VER=2 协议，不打开旧 GUI。已验证回环认证、文件/中继链路，以及经授权的真实远端首帧解码；尚未作为独立安装包发布。

## 快速开始

### Windows 新版原生应用

构建环境：Windows、Node.js 24（已验证）、.NET SDK 9、WebView2 Runtime、Python 3.8+。

获取包含 `frontend/` 的源码后，在仓库根目录执行：

```powershell
cd frontend
npm ci
npm run desktop:build
.\launch-desktop.cmd
```

构建结果位于 `frontend/native/publish/RatDesk.exe`。发布目录内的 DLL、web 与 core 资源需整体保留。

### 连接远端设备

在「设备」添加或选择目标（IP/端口或中继/ID），单击设备或圆形连接按钮输入密码，首次连接核对 TLS 指纹；认证成功自动打开远程桌面，关闭画面后可继续使用其他工具或单击设备重新打开画面。远程桌面默认仅查看，主动启用控制后才转发键鼠。

### 连接本机共享

1. 在新版 RatDesk 中进入「本机共享」，点击圆形按钮启动服务。
2. 复制显示的本机 IP、端口和临时连接密码。
3. 在另一台受信任的 RatDesk 或 Android 客户端中输入连接信息。直连需要网络可达；使用公网中继时需明确启用并配置中继服务器，等待 ID 注册成功。
4. 停止共享或关闭窗口即可结束该窗口启动的服务。

共享默认关闭，仅在用户主动启用后监听。不自动映射公网端口或修改防火墙；请仅将连接密码提供给信任的人。

### PC 与 Android 控制端

原 Python PC 客户端保留独立兼容入口（Windows 推荐新版；Linux 可继续使用原客户端）：

```powershell
python pc/ratdesk.py gui
```

Linux（X11）使用 `python3 pc/ratdesk.py gui`。Android 构建及使用方式见 [Android 文档](android/README.md)，既有发布包见 [Releases](https://github.com/flyingsprialrat/ratdesk/releases)。

## 核心能力

以下为 RatDesk 核心与新版 Windows 应用的主要功能。Android 客户端继续复用原协议。

| 能力 | 说明 |
| --- | --- |
| 远程桌面 | 实时画面、键鼠控制、多显示器、画质调整 |
| 文件传输 | 多流并发、目录传输、断点续传、远程文件管理 |
| 远程操作 | 终端、截屏、剪贴板与 Wake-on-LAN |
| 跨平台 | Windows / Linux（X11）双向互控，Android 控制端 |
| 公网接入 | 自建带认证的中继与可选 UPnP 映射 |
| 安全 | TLS 端到端、PBKDF2 认证、TOFU 指纹固定、失败锁定、访问控制 |

## 项目结构

| 目录 | 职责 |
| --- | --- |
| [`frontend/`](frontend/) | Vue 3 前端、Windows 原生 WebView2 宿主、构建与界面测试 |
| [`pc/`](pc/) | 单文件 Python 控制端与被控端核心 |
| [`android/`](android/) | Kotlin Android 控制端及跨端协议自测 |
| [`docs/`](docs/) | 开发计划、日志与测试记录 |

详细构建和隔离测试说明见 [Windows 前端文档](frontend/README.md)。

## 许可证

[MIT License](LICENSE)。Windows 新版界面参考 [Dusk](https://github.com/LoMoCatAp/Dusk) 的视觉与交互设计，相关许可见 [DUSK-LICENSE.txt](frontend/DUSK-LICENSE.txt)。

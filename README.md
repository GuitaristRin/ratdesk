# RatDesk

单文件、零依赖的远程控制工具：知道 **IP + 密码** 即可控制局域网/公网里的电脑——
实时远程桌面（画面 + 键鼠）、满速文件传输、终端、剪贴板互通。
Windows / Linux(X11) 双平台互控，**安卓端**可控制所有平台。

桌面程序还是一只卡通小老鼠：侧栏吉祥物会眨眼，窗口/任务栏/exe/APP 图标都是它，
全部由程序自己画，仓库里没有任何图片资源。

## 仓库结构

| 目录 | 内容 |
|---|---|
| [`pc/`](pc/) | Windows / Linux 被控端 + 控制端：`ratdesk.py` 单文件（纯 Python 标准库，~8600 行） |
| [`android/`](android/) | 安卓控制端：纯 Kotlin，协议与 PC 端逐字节兼容 |

## 快速开始

**电脑（被控端）**：双击 [Release](../../releases) 里的 `ratdesk-vX.Y.exe`
（或 `python ratdesk.py serve --password 强密码`），界面会显示本机 IP 和连接密码。

**电脑控制电脑**：另一台电脑运行同一程序，填 IP + 密码即可。
支持 Linux：`python3 ratdesk.py gui`。

**手机控制电脑**：安装 Release 里的 `ratdesk-android-debug.apk`，
连同一局域网，填 IP + 密码。触屏手势对齐主流远控：
单指点=左键、长按=右键、双指捏合=缩放、三指点=中键。

## 主要特性

- **实时远程桌面**：变化矩形 + zlib 分块流水线，1080p 实测 29 帧/s、
  输入→画面中位 33ms；远端锁屏自动暂停、解锁自动恢复；多显示器切换；
  画质 4 档热切换（auto 自适应分辨率）
- **文件传输**：多流并发（回环实测 ~670 MB/s）、小文件批量打包、断点续传、
  远程文件管理器、拖拽上传
- **跨平台互控**：Win↔Linux、Linux↔Linux、Android→任意；握手协商能力，
  对端不支持的动作自动置灰
- **公网访问**：自建中继（带 HMAC 密码认证）或 UPnP 端口映射
- **安全**：TLS 端到端、PBKDF2-200k 认证、TOFU 证书指纹、失败锁定、
  IP 白名单、`--no-exec` / `--read-only` / `--root` 访问控制

详见 [pc/README.md](pc/README.md) 和 [android/README.md](android/README.md)。

## 开发

```
pc/       python ratdesk.py            # 无参数直接开图形界面
android/  build_apk.bat               # 一键构建（需 JDK17 + Android SDK 34）
          run_check.bat <ip> <port> <密码>   # 协议自测（连真实被控端跑全流程）
```

## License

[MIT](LICENSE)

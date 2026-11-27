# RatDesk Android（安卓控制端）

用安卓手机控制运行 RatDesk 被控端的 Windows 电脑。
纯 Kotlin 实现，协议与 PC 端 `ratdesk.py`（PROTO_VER=2）逐字节兼容。

## 已实现（v0.1）

- **连接**：IP + 端口 + 密码直连；最近主机列表（长按删除）；画质 auto/fluent/hd/eco
- **认证**：TLS + PBKDF2-HMAC 双向挑战 + 证书指纹显示（与 PC 端同一套）
- **画面**：变化矩形 + zlib 分块帧流解码，SurfaceView 渲染，双指捏合缩放 / 平移
- **控制**（对齐 ToDesk/UU远程/RustDesk 的主流手势）：
  - 单指点 = 左键点击；单指拖 = 左键拖动
  - 长按 = 右键（震动反馈）
  - 双指捏合 = 缩放；铺满时双指竖向拖 = 滚轮；放大后双指拖 = 平移
  - 三指点 = 中键
- **键盘**：软键盘逐字符注入（隐藏输入框）；蓝牙/物理键盘直接映射 VK
- **快捷键面板**：Win/Ctrl/Alt/Shift 粘滞开关、Esc/Tab/Enter/方向/翻页、
  F1-F12、Ctrl+C/V/S/Z/A、Alt+F4、一键释放全部按键
- 屏幕常亮、旋转屏不重建会话、被控端锁屏时显示"已暂停"并在解锁后自动恢复

## 构建

Windows 上先装好 JDK17 / Android SDK(34) / Gradle，然后：

```
build_apk.bat          # 产物 ratdesk-android-debug.apk（自动规避中文路径问题）
run_check.bat <ip> <port> <密码> [画质]    # JVM 协议自测（连真实被控端跑全流程）
```

注意：AGP 拒绝非 ASCII 工程路径，脚本会先复制到 `C:\rd-build` 再构建。

## 用法

1. 电脑端启动被控端（ratdesk v1.12+）
2. 手机安装 APK（允许未知来源），连同一局域网
3. 填电脑 IP + 连接密码 → 连接

## 已知边界 / 二期方向

- 视频为 zlib+原始像素软解：720p/30fps 流畅；4K 高帧率需要 H.264 硬解
  （PC 端 Media Foundation 编码 + 手机 MediaCodec 解码）——性能提升最大的一项
- 无虚拟鼠标指针 / 摇杆 / 相对鼠标模式（RustDesk 式，游戏场景用）
- 无文件传输界面（协议已支持，UI 未做）
- 无中继模式（协议已支持，UI 未做）

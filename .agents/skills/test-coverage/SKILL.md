---
name: test-coverage
description: RatDesk 测试覆盖率硬门槛（85% 分层全量 + PR 增量）、豁免边界与 CI 门禁规范。当编写或修改业务/协议代码、补充单元测试、标注覆盖率豁免、修改 CI 覆盖率门禁，或在提交 PR 前核对测试充分性时使用。
---

# 测试覆盖率规范（Test Coverage Gate）

本 Skill 是 RatDesk 项目专属的测试质量门禁规范（独立于上游只读的 7 个通用 Skill）。目标是在保证测试确定性（见 `stable-tests`）的基础上，为三端可测核心代码建立可量化、可防回归的 **85%** 覆盖率红线。

## 1. 双重 85% 硬门槛

每次变更必须同时满足以下两项硬性指标：

1. **分层全量行覆盖率 ≥ 85%**：
   - **PC 端核心层（`pc/ratdesk.py` + `pc/ui_session.py`）**：排除明确登记的 GUI / OS 底层驱动 / 交互式 CLI 入口壳后，全量行覆盖率必须 **≥ 85%**（CI 汇总 Windows + Ubuntu 双平台 `.coverage` 数据后强卡 `coverage report --fail-under=85`）。
   - **Android 端协议层（`android/protocol/`）**：排除手动连真机自测入口 `ratdesk/check/**` 后，JaCoCo 行覆盖率（`LINE`）必须 **≥ 85%**（Gradle `jacocoTestCoverageVerification` 强卡）。
   - **Frontend 端纯 TS 逻辑层（`frontend/src/` 非 `.vue` 模块）**：基于 Node 内置测试覆盖率（`--experimental-test-coverage --test-coverage-lines=85`），纯 TS 核心逻辑行覆盖率必须 **≥ 85%**。
2. **PR 增量行覆盖率 ≥ 85%**：
   - Pull Request 中新增或修改的可测源码行，经 `diff-cover` 校验的行覆盖率必须 **≥ 85%**（校验 PC Cobertura XML 与 Android JaCoCo XML）。

> 注：PC 端 `pc/ratdesk.py`、`pc/ui_session.py` 及 `pc/tests/` 源码本身仍严格遵守**纯 Python 3.8+ 标准库零外部依赖**红线；`coverage` 与 `diff-cover` 仅作为开发机与 CI 的外部测试运行器工具，严禁在源码或测试源码中 `import`。

## 2. 豁免边界（白名单与严禁区）

### 2.1 严禁豁免的核心区域（必须实测）

以下模块或逻辑**严禁**添加 `# pragma: no cover` 或写入覆盖率排除清单：

- 线路协议与编解码（`send_msg` / `recv_msg` / `Wire` / 帧头、JPEG 与分块压缩解压）
- TLS / 证书生成 / TOFU 指纹校验 / PBKDF2 与双向 HMAC 认证 / 认证失败限流
- 公网中继协议（握手、心跳、防重放 `nonce`、错误与断线恢复）
- 路径沙箱与安全权限控制（`_safe_join`、`--root`、`--read-only`、`--no-exec`）
- 文件并发分片、断点续传、目录传输对账与校验
- 桌面帧差分算法（`_changed_rects`）、帧协议主循环与异步输入队列（`DesktopSession`）
- 主机簿与原生 UI 会话桥接核心（`HostStore`、`pc/ui_session.py`、`ServerOps`、`Cli`、`RatClient`）
- Frontend 纯 TS 适配器与错误/状态逻辑（`adapter.ts`、`desktopAdapter.ts`、`remoteErrors.ts` 等）

### 2.2 允许显式豁免的三类边界

仅以下三类强依赖图形界面、真实硬件/OS 原生桌面或交互式终端输入的胶水代码允许排除：

| 豁免类别 | 适用范围 | 说明 |
| :--- | :--- | :--- |
| `gui` | `pc/ratdesk.py` 的 Tkinter 桌面界面（`gui_main`、Canvas 绘制、弹窗代理）、`android/app/`（Activity/View UI 层）、`frontend/src/**/*.vue` 视图组件与 `frontend/src/main.ts` 挂载入口 | 无头单测 CI 无法稳定驱动真实 GUI 窗口事件循环 |
| `os-driver` | Win32 GDI/DXGI/SendInput/ViGEm 手柄/托盘/拖放/Blit 子窗口、Linux X11 `ctypes` 绑定、PowerShell 弹窗截图、局域网 UPnP 多播、本地进程查杀胶水及 `frontend/native/` C# 桌面宿主壳 | 强依赖真实桌面会话、显卡/手柄驱动或局域网路由器硬件 |
| `cli-shell` | 交互式终端菜单、命令行参数入口壳（`main`、`_menu*`、`run_client`、`ui_session.py` CLI 入口）以及 Android 手动连真机自测入口 `ratdesk/check/CheckMain.kt` | 仅负责 TTY/stdio 交互转发，不含核心协议逻辑 |

### 2.3 豁免标注格式与审批规则

在 Python 源码新增豁免时，必须在 `def` / `class` / 条件分支行尾使用统一格式注明类别与具体原因（不少于 10 个字）：

```python
def gui_main(...):  # pragma: no cover  # coverage-exempt(gui): Tkinter 桌面界面需人工实测
```

- 任何新增或扩大的豁免必须在 PR 描述的改动点与自查清单中主动披露。
- 将可测试的核心业务逻辑塞入豁免函数，或对严禁区加 `# pragma: no cover` 绕过门禁，属于代码审查 **P1 阻塞缺陷**。

## 3. 反作弊与测试质量红线

- **严禁“空跑凑数测试”**：每个新增测试用例必须对可观察返回值、协议载荷、状态变迁或错误类型做出有意义断言，不允许只调用函数不校验结果。
- **严禁削弱质量门**：不得为了达标 85% 而删除边界检查代码、降低 `.coveragerc` / `build.gradle.kts` / `package.json` / `ci.yml` 中的 `85` 阈值或随意放宽排除范围。
- **同时遵守 `stable-tests`**：新增测试不得引入真实 `sleep` 同步、无限等待或未清理的线程/Socket/临时文件。

## 4. 本地自检与排障命令

### PC 端全量与增量覆盖率

```bash
coverage erase
coverage run -m unittest discover -s pc/tests -v
coverage combine
coverage report --fail-under=85
coverage xml -o coverage-pc.xml

# 校验相对 main 的 PR 增量覆盖率（需安装 diff-cover）
diff-cover coverage-pc.xml --compare-branch=origin/main --fail-under=85
```

### Android `:protocol` 覆盖率

Windows 下遵循仓库约定，在 ASCII 临时目录执行 Gradle（与 `android/build_apk.bat` 同理）：

```bash
# Linux / macOS / CI（在 android/ 目录执行）
gradle --no-daemon :protocol:test :protocol:jacocoTestReport :protocol:jacocoTestCoverageVerification

# 校验相对 main 的增量覆盖率（在仓库根目录执行）
diff-cover android/protocol/build/reports/jacoco/test/jacocoTestReport.xml \
  --src-roots android/protocol/src/main/kotlin \
  --compare-branch=origin/main \
  --fail-under=85
```

### Frontend 纯 TS 逻辑层覆盖率

```bash
cd frontend
npm run test:coverage
```

> 完成后清理本地生成的 `.coverage*`、`coverage-pc.xml`、`htmlcov/` 及 ASCII 临时构建目录，保持工作区干净。

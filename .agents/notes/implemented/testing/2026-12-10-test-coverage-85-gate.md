# Agent 笔记：建立分层全量 85% 与 PR 增量 85% 的多端测试覆盖率门禁

状态：已实现

## 先说结论

为了给 RatDesk 的 PC 核心层、Android 协议层与 Frontend 纯 TS 逻辑层提供可量化的防回归保障，本仓库新增项目专属 Skill `.agents/skills/test-coverage/SKILL.md`，并在 `.github/workflows/ci.yml` 中落盘**分层全量 ≥ 85% + PR 增量（`diff-cover`）≥ 85%** 的双重覆盖率门禁。开发时记住三条硬规则：一是协议、认证、权限沙箱、文件传输、帧编解码与会话桥接等核心代码必须实测且严禁豁免；二是 `pc/` 源码与测试源码仍严格纯 Python 标准库零外部依赖，`coverage` 与 `diff-cover` 仅用于外部测试采集与 CI；三是原有 7 个上游通用 Skill 继续保持只读，`test-coverage` 作为本仓专属 Skill 独立维护。

## 问题

此前仓库在 `main` 上只有文档链接、决策笔记与测试稳定性静态校验，尚未配置统一的测试与覆盖率 CI 门禁：改动核心协议、认证、文件传输或 UI 会话桥接时，即使漏测关键失败路径也不会被自动化拦截。另一方面，仓库内包含大量强绑定真实桌面环境的代码：`pc/ratdesk.py` 逾万行中约一半为 Tkinter GUI 与 Win32/DXGI/ViGEm/X11 `ctypes` 驱动胶水，`android/app/` 是无 UI 测试框架的 Android Activity/View 层，`frontend/` 也包含 `.vue` 视图组件与 C# 原生桥接壳。如果对全仓一刀切强卡 85%，会迫使开发者编写大量易碎伪 Mock，背离 `stable-tests` 原则。

## 决策

本仓库采用「**项目专属 Skill + 分层全量 ≥ 85% + PR 增量 ≥ 85%**」的覆盖率治理方案：

1. **规范落在项目专属 Skill，不破坏上游只读边界**：
   - 新增 `.agents/skills/test-coverage/SKILL.md` 定义 85% 双门禁、白名单豁免类别（`gui` / `os-driver` / `cli-shell`）、统一豁免注释格式与反作弊红线，并在 `AGENTS.md`、`.github/pull_request_template.md` 与 `.github/ai-pr-review/review-prompt.md` 挂载。
   - 原有 7 个上游通用 Skill 保持零修改，仍可通过单向覆盖同步命令安全升级。
2. **PC 端使用 `coverage.py`（仅外部测试/CI）+ 跨平台合并全量门禁**：
   - 根目录 `.coveragerc` 覆盖 `pc/ratdesk.py` 与 `pc/ui_session.py`，开启 `concurrency = thread`、`parallel = True` 与跨平台 `[paths]` 归一化。
   - CI 在 `windows-latest` 与 `ubuntu-latest` 分别运行 `coverage run -m unittest discover -s pc/tests -v`，汇总 `coverage combine` 后强卡 `coverage report --fail-under=85`。
   - 仅对明确白名单内的 `gui` / `os-driver` / `cli-shell` 块首行标注 `# pragma: no cover  # coverage-exempt(<category>): <reason>`。
3. **Android 端对 `:protocol` 启用 Gradle 内置 JaCoCo 85% 门禁**：
   - `android/protocol/build.gradle.kts` 启用 `jacoco`（0.8.12），排除手动连真机自测入口 `ratdesk/check/**`，通过 `jacocoTestCoverageVerification` 强卡行覆盖率（`LINE`）`>= 0.85`。
   - `android/app/` UI 层暂显式排除。
4. **Frontend 端对纯 TS 逻辑层启用 Node 原生 85% 覆盖率门禁**：
   - `frontend/package.json` 增加 `test:coverage` 脚本，使用 Node 原生 `--experimental-strip-types --experimental-test-coverage --test-coverage-lines=85` 强卡非 `.vue` 纯 TS 逻辑层（排除 `main.ts`、`env.d.ts`、`types.ts`、`*.vue` 与 `frontend/native/`），零新增第三方依赖。
5. **PR 增量覆盖率（`diff-cover`）≥ 85% 门禁**：
   - `.github/workflows/ci.yml` 新增 `diff-coverage-gate` 任务（仅 `pull_request` 触发），使用 `diff-cover` 分别校验 PC `coverage-pc.xml` 与 Android `jacocoTestReport.xml` 的 PR 变更行覆盖率 ≥ 85%。

### 正确做法

- 修改协议、认证、中继、权限、文件传输、会话桥接或前端纯 TS 适配器逻辑时，同步在对应单测文件中补齐带明确断言的确定性测试，确保全量与 PR 变更行均 ≥ 85%。
- 确需新增无法在无头 CI 执行的 GUI 或 OS 驱动胶水时，使用 `# pragma: no cover  # coverage-exempt(gui|os-driver|cli-shell): <具体原因>` 标注，并在 PR 描述中披露。

### 不要这样做

- 不要为凑覆盖率编写无断言空跑测试、削弱断言，或把核心业务逻辑塞进豁免函数。
- 不要在 `pc/` 源码或测试源码中 `import coverage` 或引入任何第三方 Python 包。
- 不要直接编辑 `.agents/skills/` 下原有的 7 个上游同步 Skill。

## 考虑过的备选方案

### 备选方案一：仅卡 PR 增量覆盖率，不设存量核心全量门禁

接入最快、短期改测试量最少。未采用是因为 `pc/ratdesk.py` 与 `android/protocol` 存量协议和认证路径此前缺少自动化覆盖基线，只卡增量无法防止存量承重墙逻辑回归。

### 备选方案二：全仓无排除强制 85%（含 mock Tkinter/Win32/X11/Android UI/Vue 组件）

表面覆盖数字最全。未采用是因为无头 CI 下强行 mock 图形事件循环、DirectX/GDI/X11/ViGEm C-ABI 与 Android Activity 会制造高脆弱性伪测试，维护成本远超收益。

### 备选方案三：直接修改上游 `stable-tests` Skill 或自研 Python `trace` 脚本

前者破坏上游 7 个只读 Skill 的同步边界；后者缺乏线程/跨平台合并及 Cobertura XML / `diff-cover` 生态支持。

## 后果

- **收益**：PC 核心层、Android 协议层与 Frontend 纯 TS 逻辑层均建立 ≥ 85% 量化防回归门禁，PR 变更同步受 85% 增量约束；保持 PC 运行期零依赖与上游 Skill 只读边界。
- **代价**：新增 `.coveragerc`、`test-coverage` Skill 与多作业 CI 流水线；需在 Code Review 中把关 `# pragma: no cover` 不被滥用；GUI/OS 驱动层仍需人工/实机回归。
- **需要重新评估的触发条件**：
  - 未来若将 `pc/ratdesk.py` 拆分为核心模块与 GUI/驱动模块，可将 `.coveragerc` 改为按文件排除。
  - 未来若为 `android/app/` 引入 Robolectric/ViewModel 分层或为 `frontend/` 引入 Vitest 组件测试，可将可测 UI 状态层逐步纳入 85% 门禁。

## 验证

- `coverage erase && coverage run -m unittest discover -s pc/tests -v && coverage combine && coverage report --fail-under=85`
- `coverage xml -o coverage-pc.xml`
- `gradle --no-daemon :protocol:test :protocol:jacocoTestReport :protocol:jacocoTestCoverageVerification`
- `cd frontend && npm run test:coverage`
- `diff-cover coverage-pc.xml --compare-branch=origin/main --fail-under=85`
- `diff-cover android/protocol/build/reports/jacoco/test/jacocoTestReport.xml --src-roots android/protocol/src/main/kotlin --compare-branch=origin/main --fail-under=85`
- `node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs`
- `node .agents/skills/project-docs/scripts/check-docs-links.mjs`

## 适用范围

- `.agents/skills/test-coverage/`
- `.coveragerc`
- `.github/workflows/ci.yml`
- `.github/ai-pr-review/review-prompt.md`
- `.github/pull_request_template.md`
- `AGENTS.md`
- `pc/ratdesk.py`
- `pc/ui_session.py`
- `pc/tests/`
- `android/protocol/build.gradle.kts`
- `android/protocol/src/test/`
- `frontend/package.json`
- `frontend/tests/`

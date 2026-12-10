# Agent 笔记：以原版拷贝与项目层适配方式接入工程规范与 Skill 体系

状态：已实现

## 先说结论

为了让 RatDesk 的日常开发、代码自审、缺陷记录与发版流程具备可重复执行的工程规范，本仓库把 7 个通用 Skill（AI 编码助手按需加载的专项作业规范）和配套治理模板直接拷贝落盘到了仓库内，并在仓库入口 `AGENTS.md` 与 `.github/` 模板层做 RatDesk 专属适配。开发时记住一条硬边界：`.agents/skills/` 下的 7 个 Skill 目录保持与上游规范库原版一致、**不要就地修改**，所有项目专属规则只写在 `AGENTS.md`、`.agents/notes/`、`docs/bug-records/AGENTS.md` 和 `.github/` 中，这样日后才能一键覆盖同步上游规范更新。

## 问题

RatDesk 同时包含单文件纯 Python 端（`pc/ratdesk.py`）和纯 Kotlin 安卓端（`android/`），且存在严格的 `PROTO_VER = 2` 跨端逐字节兼容与防回归要求。如果不把代码自审、缺陷台账、架构决策笔记、Git 安全推送和发版说明这些工程规范沉淀进仓库，不同会话、不同机器和 CI 环境中就会出现规则漂移，也会反复丢失历史取舍。同时，规范资产本身还会从外部通用规范库持续演进，需要一种既能让仓库自包含运行、又不会在后续同步时覆盖项目定制内容的接入方式。

## 决策

本仓库采用「**Skill 原版落盘 + 治理层项目定制**」的两层分离结构：

1. **按技术栈精选 7 个上游 Skill 落盘至 `.agents/skills/`**：引入 `agent-notes`、`bug-record`、`code-review`、`git-workflow`、`project-docs`、`release-notes`、`stable-tests`，不引入与本仓无关的 `database-standards`（本仓无数据库）和云端 `ops-runbook` 模板。RatDesk 后续按需自建的项目专属 Skill（如 `.agents/skills/test-coverage/`）独立归本仓维护，不在上游同步列表中。
2. **上游 7 个 Skill 保持原版只读边界**：上述 7 个 Skill 目录及其内置校验脚本（含 `verify-test-stability.mjs`）均保持与上游规范库原版逐字节一致，不针对 RatDesk 做局部魔改。日后规范库升级时，用初始化脚本的单向覆盖同步命令只刷新这 7 个上游目录，不会触碰任何 RatDesk 定制文件或项目专属 Skill：

   ```powershell
   node <myskills-repo>/scripts/init-project.mjs `
     --target <ratdesk-repo> `
     --skills agent-notes,bug-record,code-review,git-workflow,project-docs,release-notes,stable-tests `
     --no-agents-md `
     --force
   ```

3. **项目专属约束统一收口在治理层**：
   - 根目录 `AGENTS.md` 承担 RatDesk 专属红线（PC 端零第三方依赖、跨端 `PROTO_VER = 2` 兼容、Android ASCII 临时目录构建、进程精准清理、单主干 `main` 与 PR 授权边界）及真实最小验证矩阵。
   - `.github/` 模板（PR 模板、Issue 表单、AI PR Review Prompt）清理了无关的数据库与 `preview` 分支措辞，改为聚焦跨端协议与 PC 零外部依赖检查。
   - `docs/bug-records/AGENTS.md` 补充适合本仓的跨端编号约定（通用 `BUG-XX`，跨端细分可用 `P-XX` / `A-XX` / `X-XX`）。
   - `.gitignore` 忽略 `.artifacts/`，避免本地生成只读决策看板产物被误提交。
4. **GitHub Pages 看板工作流默认仅手动触发**：`.github/workflows/deploy-agent-notes-board.yml` 仅保留 `workflow_dispatch`（手动在 GitHub Actions 页面点击运行），注释保留 `push` 自动触发块；待仓库在 GitHub `Settings → Pages` 中启用 `GitHub Actions` 来源后再取消注释，避免首次推 `main` 即触发失败告警。

### 正确做法

- 需要补充 RatDesk 专属编码规范或验证命令时，修改根目录 `AGENTS.md` 或在 `.agents/notes/implemented/` 新增对应决策笔记。
- 上游通用 Skill 或校验脚本更新后，运行带 `--no-agents-md --force` 的 `init-project.mjs` 命令同步刷新 `.agents/skills/`，再执行文档与笔记校验确认兼容。
- 编写 Python 或 Kotlin 测试时，人工按 `.agents/skills/stable-tests/SKILL.md` 的有界等待、禁止 `sleep` 同步与资源清理红线自查。

### 不要这样做

- 不要直接编辑 `.agents/skills/` 下上述 7 个上游 Skill 的 `SKILL.md` 或 `.mjs` 脚本来塞入 RatDesk 专属规则；下次同步时这些改动会被 `--force` 静默覆盖（项目专属规则可写在 `AGENTS.md`、`.agents/notes/` 或独立命名的项目专属 Skill 中）。
- 不要在未开启 GitHub Pages（GitHub Actions 模式）前取消 `.github/workflows/deploy-agent-notes-board.yml` 中 `push` 触发块的注释，否则每次更新笔记并推到 `main` 都会触发红色失败记录。

## 考虑过的备选方案

### 备选方案一：通过 `plugins.json` 或全局目录零拷贝挂载本地规范库

最吸引人的理由是上游规范库一改、本机所有仓库立刻生效，且不增加仓库文件数。未采用是因为该方式强绑定本机绝对路径和特定客户端（Antigravity），换机器、其他 AI 工具以及 GitHub Actions CI（`verify-agent-notes.yml`、`verify-docs.yml`）都无法直接读取 `.agents/skills/.../scripts/*.mjs`，导致文档与笔记门禁无法在 CI 落地。

### 备选方案二：全量引入 8 个 Skill 并在本仓直接魔改 `verify-test-stability.mjs` 支持 Python/Kotlin

全量引入省去筛选步骤，且给本仓副本补写 Python/Kotlin 正则规则可以立刻获得静态扫描。未采用是因为引入无关的 `database-standards` 与云端 `ops-runbook` 会持续制造上下文噪声；而就地魔改 `verify-test-stability.mjs` 会打破 `.agents/skills/` 与上游规范库的原版一致性，后续同步不得不手工合并冲突。Python/Kotlin 静态规则应优先沉淀回上游通用规范库，再通过单向同步回流本仓。

### 备选方案三：保留 `deploy-agent-notes-board.yml` 的 `push` 自动部署

最省事，推到 `main` 即自动更新看板网页。未采用是因为如果仓库尚未在 GitHub Settings 开启 Pages（GitHub Actions 模式），首次把 `.agents/notes/` 推到 `main` 就会在 Actions 中报错，干扰正常 CI 信号。

## 后果

- **收益**：仓库完全自包含，GitHub Actions CI、多机环境与不同 AI 编码工具均可直接生效；`.agents/skills/` 零分叉，后续升级维护成本低；无数据库与云端运维噪声。
- **代价**：仓库内新增 7 个 Skill 目录与模板文件（上游规范库更新时需手动执行单向覆盖同步命令）；`verify-test-stability.mjs` 在上游补齐 Python/Kotlin 规则前对本仓代码只起到空跑门禁作用，Python/Kotlin 测试稳定性仍需人工按 Skill 审查。
- **需要重新评估的触发条件**：
  - 上游规范库为 `verify-test-stability.mjs` 新增 Python/Kotlin 规则时，执行单向同步并更新 `AGENTS.md` 中的验证矩阵说明。
  - RatDesk 未来引入 SQLite/Room 等本地持久化存储时，再按需追加 `database-standards` Skill。
  - 仓库在 GitHub 启用 Pages（GitHub Actions 模式）后，取消 `deploy-agent-notes-board.yml` 中的 `push` 触发注释并更新本笔记。

## 验证

- `node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs`
- `node .agents/skills/project-docs/scripts/check-docs-links.mjs`
- `node .agents/skills/stable-tests/scripts/verify-test-stability.mjs`
- `node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs --bundle .agents/notes .artifacts/agent-notes-board/index.html "RatDesk 工程决策看板"`

## 适用范围

- `AGENTS.md`
- `.agents/skills/`
- `.agents/notes/`
- `docs/bug-records/`
- `.github/`
- `.editorconfig`
- `SECURITY.md`
- `.gitignore`

---
name: git-workflow
description: Git 提交信息、分支模型、原子提交、敏感信息防护与安全推送/PR 交付规范。当需要创建分支、暂存提交、编写 commit message、核对推送目的地、处理脏工作区、提交或更新 Pull Request 时使用。
---

# Git 提交、分支与安全交付规范

本 Skill 规定日常开发的 Git 协作规范与安全推送红线。涉及复杂推送核验、fork 双仓、脏工作区 worktree 隔离或固定 SHA 先审后推时，按需阅读 [references/safe-delivery.md](references/safe-delivery.md)。

## 1. 授权边界（默认规则，以仓库 `AGENTS.md` 为准）

- **只读优先**：单独咨询、规划或独立代码审查保持只读，不修改文件、不执行写类 Git 操作。
- **提交与推送授权**：未经用户明确要求或仓库 `AGENTS.md` 明确授权，不擅自执行 `git commit`、`git push`。
- **提 PR 前先询问**：新建 PR（含草稿）、重开 PR 或向已有开放 PR 的来源分支推送新提交前，先向用户写明**仓库、来源分支、目标分支与操作**并获明确同意（用户已明确指示本次具体 PR 操作时直接执行；仅同意开发计划不算自动同意提 PR）。
- **破坏性操作红线**：合并 PR、强推（`--force`）、改写已发布历史（rebase/reset 已推提交）、删除远端分支等操作必须获得另行明确授权。

## 2. Commit Message 规范（Conventional Commits）

```text
<type>(<scope>): <中文摘要>

- 可选正文：逐条说明具体变更、原因与影响范围

Footer（如 Closes #123）
```

常用 `type`：

| type | 说明 |
| :--- | :--- |
| `feat` | 新功能 |
| `fix` | 修复缺陷 |
| `docs` | 文档变更 |
| `refactor` | 重构（既非新功能也非修 Bug） |
| `perf` | 性能优化 |
| `test` | 增加或修改测试 |
| `style` | 纯代码格式（不影响逻辑） |
| `chore` | 构建、脚本、工具或依赖调整 |
| `ci` | CI/CD 工作流与仓库治理配置 |

`scope` 按当前仓库的实际模块或目录命名（如 `server`、`web`、`db`、`skills`、`docs`、`ci`）。

示例：

```text
feat(auth): 增加滑动令牌轮换支持

- 在刷新接口签发新访问令牌并吊销旧会话
- 补充过期与并发刷新单元测试

Closes #42
```

## 3. 分支模型与命名

推荐双主干集成模式（单主干项目可将 `preview` 替换为 `main`）：

| 分支类型 | 命名格式 | 用途说明 |
| :--- | :--- | :--- |
| 生产主分支 | `main`（或 `master`） | 始终保持可部署状态，由维护者从集成分支合入 |
| 集成分支 | `preview`（若启用） | 日常功能 PR 的默认合入目标，禁止直接作为任务分支推送 |
| 功能分支 | `feat/<主题>` | 新功能开发，关联 Issue 时可写 `feat/123-topic` |
| 修复分支 | `fix/<主题>` | 缺陷修复 |
| 文档分支 | `docs/<主题>` | 纯文档或规范调整 |
| 重构/杂项 | `refactor/<主题>`、`chore/<主题>` | 重构、构建与 CI 调整 |

**分支复用纪律**：仅当任务分支主题相同、仍在开发中且整条 PR 差异均属于当前任务时才复用；处于 `main` / `preview` / 分离 HEAD 或已有不相关改动时，从目标仓最新基线新建独立任务分支。

## 4. 原子提交与提交前检查清单

- **一个小步一件事**：每次提交对应一个可独立说明、独立审查、独立回退的意图。
- **精准暂存**：按明确路径或 `git add -p` 分块暂存，不盲目 `git add -A` 夹带无关或临时文件。
- **提交前逐项核对**：
  1. `git status --short --branch`：确认分支归属正确、无未预期文件。
  2. `git diff --cached` 与 `git diff --cached --check`：阅读完整暂存补丁，消除尾随空白/冲突标记。
  3. 排除构建产物、依赖目录与本地缓存（`node_modules/`、`target/`、`dist/`、`build/`、`.artifacts/`、IDE 状态、临时日志）。
  4. **敏感信息零泄露**：不含 `.env`、密码、Token、API Key、证书、私钥、内网真实凭据或个人隐私数据。
  5. 确认 `git config user.email` 与目标 Git 托管账号邮箱一致。
  6. 钩子（pre-commit / commit-msg）失败时排查根因，**禁止使用 `--no-verify` 绕过**。
  7. 已推送历史优先新提交，不随意 `--amend`。

## 5. 交付前验证与安全推送

- **按范围验证，诚实报告**：日常提交跑受影响范围的最小验证；发版/提审按项目要求跑全量验证。未运行的检查如实标明「未运行」。
- **交付前自审**：创建 PR 或向开放 PR 追加提交前，结合 `code-review` 对目标分支最新 `baseSha` 至最终 `headSha` 的三点差异 `git diff <baseSha>...<headSha>` 与 `git diff --check <baseSha>...<headSha>` 做最终复核。
- **安全推送与脏工作区处理**：遇到脏工作区隔离（`git worktree`）、fork 双仓核对、多 pushUrl 防护、条件快进推送（`--force-with-lease=<ref>:<tip>`）或合并性预检（`git merge-tree --write-tree`）时，严格按 [references/safe-delivery.md](references/safe-delivery.md) 执行。

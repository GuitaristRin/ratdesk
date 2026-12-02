<!-- BEGIN workbench-pointer · v1 · 勿手改本块（由 GuitaristRin/Projects 统一维护；改模板请改 templates/repo-AGENTS-block.md） -->
> **本文件只写本仓特有的规则。跨仓通用约定不在本仓重复**，唯一真源是工作台文档库：
> - Windows：`%USERPROFILE%\Documents\Projects\AGENTS.md`
> - Linux：`~/projects/AGENTS.md` → `~/projects/Arcturius/AGENTS.md`（按序取第一个存在的）
> - 远端：<https://github.com/GuitaristRin/Projects/blob/main/AGENTS.md>
>
> 动手之前先读它。**读不到就在报告里写明「工作台未读到」**，然后按本文件执行，不要猜。
> 新发现的通用规则先回流工作台（`docs/09-回流与同步.md`），本文件只留引用，不抄正文。
> 冲突优先级：用户当前明确指令 > 本仓特有规则 > 工作台通用规则。
<!-- END workbench-pointer -->

# RatDesk · 本仓特有规则

## 真源

- **线路协议**：[spec/protocol.md](spec/protocol.md)。各端不共享实现，只共享 spec；改协议先改 spec。
- **参考实现**：`pc/ratdesk.py`。Rust 重写达到等价之前，它是行为真值，不删、不改。
- **在途任务**：[docs/proposed/](docs/proposed/)。
- **黄金向量**：`spec/vectors/v2.json`，由 `python -I spec/vectors/gen_vectors.py` 从 `ratdesk.py` 生成。
  这是只读夹具：测试红了只修实现，不改向量；向量错了先改 spec 或生成脚本，再重新生成。

## 兼容底线

- 线路和现有 Android 端（`android/`）逐字节兼容；`PROTO_VER` 只能随 spec 一起改。
- `~/.ratdesk/` 下的证书、`known_hosts.json`、`hosts.json`、`.lpart` 都是持久化契约：
  重写必须能直接读，证书**不得重新生成**（重新生成会让指纹和目标机 ID 都变掉）。

## Rust 部分

- 除 `ratdesk-platform` 外，所有 crate 都 `#![forbid(unsafe_code)]`。
- 提交前：`cargo fmt --check`、`cargo clippy --workspace -- -D warnings`、`cargo test --workspace`。

## 验证

- 互操作：Rust ↔ Python 两个方向都要跑；Android 用 `android/run_check.bat <ip> <port> <密码>`。
- 远程桌面改动要出真机截图，并给帧率 / 延迟数字（v1.15 基线：1080p 29 fps，输入到画面中位 33 ms）。

## 提交纪律

> 按工作台 `AGENTS.md` §5 和 `docs/03-提交.md` 执行；下面是按本仓要求摘录的要点，两边冲突时以工作台为准。

**分支**：Rust 重写在 `takahashi-refac` 分支上做；`main` 保持 v1.15 现状。

**标题**：`<type>(<scope>): <中文摘要>`，摘要写做完的结果，不写「修改了 X」。

- type：`feat` `fix` `refactor` `perf` `test` `docs` `build` `chore` `style`，小写。
- 本仓 scope：`proto` `core` `platform` `net` `cli` `relay`（Rust crate 或功能）·
  `pc`（Python 端）· `android` · `spec`。只涉及一个子项目的小改动可以省略 scope。
- 破坏性变更在 type 后加 `!`，正文写影响和迁移办法；**改 `PROTO_VER` 一定算破坏性变更**。

**正文**：中文，每句以句号结尾；写清**为什么**（促成改动的 bug、实测数据、被否掉的方案）。
多项改动用 `-` 列要点；交叉引用写 `参 <doc> §<节>`。目标是一年后只看 `git log` 就能懂。

**粒度**：一个逻辑单元一次提交。判据：回滚它会不会连带回滚不该回滚的东西？会，就拆开。
按「必须一起编译 / 可以独立回滚」拆，不按文件数拆。新增或升级依赖单独一个提交，写清原因。

**提交前**：

1. `git status` + `git diff`，确认实际改了什么。
2. 只 `git add` 本次相关的文件，不用 `git add .`；核对暂存区没有混进无关的删除。
3. 撤掉本地调试用的路径覆盖、临时开关和 `[patch]`。
4. 跑相称的检查（Rust 部分见上文「Rust 部分」），不新增告警。

**边界**：本地提交可以主动做；**推送必须等明确指示**；禁止 force-push、改写已推送历史和绕过 hooks；
tag 和 release 等指示。不建 `*_log.md` 这类流水账：历史看 `git log`，裁定看 `docs/DECISIONS.md`。

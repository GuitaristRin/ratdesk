//! 抓屏、键鼠注入、剪贴板、光标、锁屏状态（Windows GDI + SendInput，Linux X11 + XTest）。
//!
//! 全仓唯一允许 `unsafe` 的 crate：每个 `unsafe` 块必须带 `// SAFETY:` 注释，
//! 对外只暴露安全接口。初始化惰性 + 显式门控；能力缺失时响亮报错，不静默降级。
//! 当前是 M0 骨架，尚未实现。
#![deny(clippy::undocumented_unsafe_blocks)]

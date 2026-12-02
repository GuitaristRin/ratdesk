//! `ratdesk_core::fs::Fs` 的真实实现（std::fs）。

/// 真实文件系统。
#[derive(Debug, Default, Clone, Copy)]
pub struct RealFs;

// WP2：impl ratdesk_core::fs::Fs for RealFs —— 语义见 trait 文档；
// metadata 不跟随符号链接，read_dir 跳过读不到元数据的项。

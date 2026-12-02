//! 断点续传 sidecar `<path>.lpart`（spec §4.6）。文件名和 JSON 格式是持久化契约，
//! Python 和 Rust 被控端必须能互相续传——键名写死，用格式测试锁住。

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Sidecar {
    pub size: u64,
    pub nstreams: Option<u32>,
    /// 已完成的段 `[offset, len]`。
    #[serde(default)]
    pub done: Vec<(u64, u64)>,
}

/// `<path>.lpart`。
pub fn sidecar_path(target: &Path) -> PathBuf {
    unimplemented!("WP2：参 spec §4.6")
}

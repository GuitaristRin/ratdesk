//! 会话工作目录与 `--root` 路径守卫（spec §4.4 文首、§5；py:483–515）。

use std::path::{Path, PathBuf};

use crate::fs::Fs;

/// 一条控制连接的会话状态。
#[derive(Debug, Clone)]
pub struct Session {
    pub root: Option<PathBuf>,
    pub cwd: PathBuf,
}

impl Session {
    /// 有 root 时 cwd 从 root 开始，否则从进程当前目录开始。
    pub fn new(root: Option<PathBuf>, process_cwd: PathBuf) -> Self {
        unimplemented!("WP2：参 py:484")
    }

    /// 相对路径按 cwd 解析并规范化；设了 root 时，解析结果（跟随符号链接后）必须在 root 内，
    /// 否则返回 `PermissionDenied`（错误文案参照 Python）。Windows 上比较时不区分大小写。
    pub fn resolve(&self, fs: &dyn Fs, p: &str) -> std::io::Result<PathBuf> {
        unimplemented!("WP2：参 py:488–500")
    }
}

/// 把批量传输的相对路径安全地拼到 `base` 下（规则见 `ratdesk_proto::batch::validate_rel`），
/// 设了 root 时再做一次越界检查。
pub fn safe_join(
    fs: &dyn Fs,
    base: &Path,
    rel: &str,
    root: Option<&Path>,
) -> std::io::Result<PathBuf> {
    unimplemented!("WP2：参 py:503–515")
}

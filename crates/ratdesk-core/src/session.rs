//! 会话工作目录与 `--root` 路径守卫（spec §4.4 文首、§5；py:483–515）。

use std::io;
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
        let root = root.map(|r| {
            if r.is_absolute() {
                r
            } else {
                process_cwd.join(r)
            }
        });
        let cwd = root.clone().unwrap_or(process_cwd);
        Self { root, cwd }
    }

    /// 相对路径按 cwd 解析并规范化；设了 root 时，解析结果（跟随符号链接后）必须在 root 内，
    /// 否则返回 `PermissionDenied`（错误文案参照 Python）。Windows 上比较时不区分大小写。
    pub fn resolve(&self, fs: &dyn Fs, p: &str) -> io::Result<PathBuf> {
        let candidate = if Path::new(p).is_absolute() {
            PathBuf::from(p)
        } else {
            self.cwd.join(p)
        };
        match &self.root {
            Some(root) => check_root(fs, root, candidate),
            None => Ok(candidate),
        }
    }
}

/// 把批量传输的相对路径安全地拼到 `base` 下（规则见 `ratdesk_proto::batch::validate_rel`），
/// 设了 root 时再做一次越界检查。
pub fn safe_join(fs: &dyn Fs, base: &Path, rel: &str, root: Option<&Path>) -> io::Result<PathBuf> {
    let parts = ratdesk_proto::batch::validate_rel(rel).map_err(|_| {
        io::Error::new(
            io::ErrorKind::PermissionDenied,
            format!("非法相对路径: {rel:?}"),
        )
    })?;
    let mut path = base.to_path_buf();
    for part in parts {
        path.push(part);
    }
    match root {
        Some(root) => check_root(fs, root, path),
        None => Ok(path),
    }
}

fn check_root(fs: &dyn Fs, root: &Path, candidate: PathBuf) -> io::Result<PathBuf> {
    let canonical_root = fs.canonicalize(root).unwrap_or_else(|_| root.to_path_buf());
    let canonical_candidate = canonicalize_lenient(fs, &candidate)?;
    if !is_within(&canonical_root, &canonical_candidate) {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            format!("路径超出被控端 --root 限制: {}", candidate.display()),
        ));
    }
    Ok(canonical_candidate)
}

fn canonicalize_lenient(fs: &dyn Fs, path: &Path) -> io::Result<PathBuf> {
    if let Ok(canonical) = fs.canonicalize(path) {
        return Ok(canonical);
    }
    let Some(parent) = path.parent() else {
        return fs.canonicalize(path);
    };
    if parent == path {
        return fs.canonicalize(path);
    }
    let canonical_parent = canonicalize_lenient(fs, parent)?;
    Ok(match path.file_name() {
        Some(name) => canonical_parent.join(name),
        None => canonical_parent,
    })
}

fn is_within(root: &Path, candidate: &Path) -> bool {
    if candidate == root {
        return true;
    }
    #[cfg(windows)]
    {
        let root = root.to_string_lossy().to_lowercase();
        let candidate = candidate.to_string_lossy().to_lowercase();
        let prefix = format!("{root}{}", std::path::MAIN_SEPARATOR);
        candidate.starts_with(&prefix)
    }
    #[cfg(not(windows))]
    {
        candidate.starts_with(root)
    }
}

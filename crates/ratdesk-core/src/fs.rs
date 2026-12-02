//! 文件系统抽象。真实实现 `RealFs` 在 `ratdesk-platform`；测试用内存实现（WP2 自建）。
//! 只收录被控端操作实际要用的原语（参 spec §4.4–§5），不预留。

use std::io::{self, Read, Seek, Write};
use std::path::{Path, PathBuf};

/// 文件元数据（`ls`/`stat` 需要的部分）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Meta {
    pub is_dir: bool,
    pub len: u64,
    /// 修改时间，Unix 秒。
    pub mtime: i64,
}

pub trait ReadSeek: Read + Seek + Send {}
impl<T: Read + Seek + Send> ReadSeek for T {}
pub trait WriteSeek: Write + Seek + Send {}
impl<T: Write + Seek + Send> WriteSeek for T {}

pub trait Fs: Send + Sync {
    /// 不跟随符号链接的元数据。
    fn metadata(&self, p: &Path) -> io::Result<Meta>;
    /// 目录项（名字 + 元数据）；读不到元数据的项跳过（与 Python `_entries` 一致）。
    fn read_dir(&self, p: &Path) -> io::Result<Vec<(String, Meta)>>;
    fn create_dir_all(&self, p: &Path) -> io::Result<()>;
    /// `del` 语义：文件直接删，目录递归删。
    fn remove_all(&self, p: &Path) -> io::Result<()>;
    /// 解析符号链接后的绝对路径（`--root` 守卫用）。
    fn canonicalize(&self, p: &Path) -> io::Result<PathBuf>;
    fn open_read(&self, p: &Path) -> io::Result<Box<dyn ReadSeek>>;
    /// 打开已有文件读写，不截断（分段并发写入用）。
    fn open_rw(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>>;
    /// 新建或截断为空文件。
    fn create_truncate(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>>;
    fn read_to_string(&self, p: &Path) -> io::Result<String>;
    fn write_string(&self, p: &Path, s: &str) -> io::Result<()>;
}

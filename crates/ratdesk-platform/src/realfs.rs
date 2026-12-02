//! `ratdesk_core::fs::Fs` 的真实实现（std::fs）。

use std::fs::{File, OpenOptions};
use std::io;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use ratdesk_core::fs::{Fs, Meta, ReadSeek, WriteSeek};

/// 真实文件系统。
#[derive(Debug, Default, Clone, Copy)]
pub struct RealFs;

impl Fs for RealFs {
    fn metadata(&self, p: &Path) -> io::Result<Meta> {
        let meta = std::fs::symlink_metadata(p)?;
        Ok(Meta {
            is_dir: meta.is_dir(),
            len: if meta.is_dir() { 0 } else { meta.len() },
            mtime: mtime_secs(&meta),
        })
    }

    fn read_dir(&self, p: &Path) -> io::Result<Vec<(String, Meta)>> {
        let mut out = Vec::new();
        for entry in std::fs::read_dir(p)? {
            let entry = entry?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let meta = match std::fs::symlink_metadata(entry.path()) {
                Ok(meta) => Meta {
                    is_dir: meta.is_dir(),
                    len: if meta.is_dir() { 0 } else { meta.len() },
                    mtime: mtime_secs(&meta),
                },
                Err(_) => continue,
            };
            out.push((name, meta));
        }
        Ok(out)
    }

    fn create_dir_all(&self, p: &Path) -> io::Result<()> {
        std::fs::create_dir_all(p)
    }

    fn remove_all(&self, p: &Path) -> io::Result<()> {
        let meta = std::fs::symlink_metadata(p)?;
        if meta.is_dir() {
            std::fs::remove_dir_all(p)
        } else {
            std::fs::remove_file(p)
        }
    }

    fn canonicalize(&self, p: &Path) -> io::Result<PathBuf> {
        std::fs::canonicalize(p)
    }

    fn open_read(&self, p: &Path) -> io::Result<Box<dyn ReadSeek>> {
        Ok(Box::new(File::open(p)?))
    }

    fn open_rw(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>> {
        Ok(Box::new(OpenOptions::new().read(true).write(true).open(p)?))
    }

    fn create_truncate(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>> {
        Ok(Box::new(File::create(p)?))
    }

    fn read_to_string(&self, p: &Path) -> io::Result<String> {
        std::fs::read_to_string(p)
    }

    fn write_string(&self, p: &Path, s: &str) -> io::Result<()> {
        std::fs::write(p, s)
    }
}

fn mtime_secs(meta: &std::fs::Metadata) -> i64 {
    meta.modified()
        .ok()
        .and_then(|time| time.duration_since(UNIX_EPOCH).ok())
        .map(|duration| duration.as_secs() as i64)
        .unwrap_or(0)
}

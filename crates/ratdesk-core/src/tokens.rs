//! 数据通道令牌表：32 字节随机 hex，TTL 120 s，每次使用续期（spec §5；py:518–541）。

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use crate::desktop::DesktopShared;

pub const TOKEN_TTL: Duration = Duration::from_secs(120);

/// 批量上传的累计结果（`put_batch_end` 返回）。
#[derive(Debug, Default)]
pub struct BatchStats {
    pub files: u64,
    pub bytes: u64,
    pub done: Vec<String>,
}

/// 令牌指向的工作。可变部分各自加锁：同一个令牌会被多条数据连接并发使用。
#[derive(Debug)]
pub enum TokenRec {
    Put {
        path: PathBuf,
        sidecar: PathBuf,
        size: u64,
        nstreams: u32,
        done: Mutex<Vec<(u64, u64)>>,
    },
    Get {
        path: PathBuf,
    },
    BatchPut {
        path: PathBuf,
        root: Option<PathBuf>,
        stats: Mutex<BatchStats>,
    },
    BatchGet {
        path: PathBuf,
        root: Option<PathBuf>,
        files: Vec<(String, u64)>,
    },
    /// `down`：被控端发；否则被控端收。
    Speed {
        size: u64,
        down: bool,
    },
    Desktop(Arc<DesktopShared>),
}

#[derive(Debug, Default)]
pub struct Tokens {
    map: Mutex<HashMap<String, (Arc<TokenRec>, Duration)>>,
}

impl Tokens {
    /// 登记一条工作，返回新令牌；顺带清掉已过期的令牌。
    pub fn issue(&self, rec: TokenRec, now: Duration) -> String {
        let mut raw = [0u8; 32];
        getrandom::fill(&mut raw).expect("系统随机数不可用");
        let token = ratdesk_proto::hex::encode(&raw);
        let mut map = self.lock();
        map.retain(|_, (_, expires)| *expires > now);
        map.insert(token.clone(), (Arc::new(rec), now + TOKEN_TTL));
        token
    }

    /// 查令牌；有效则续期并返回，过期或不存在返回 `None`。
    pub fn get(&self, token: &str, now: Duration) -> Option<Arc<TokenRec>> {
        let mut map = self.lock();
        let (rec, expires) = map.get(token).cloned()?;
        if expires < now {
            map.remove(token);
            return None;
        }
        map.insert(token.to_owned(), (rec.clone(), now + TOKEN_TTL));
        Some(rec)
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, HashMap<String, (Arc<TokenRec>, Duration)>> {
        self.map
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

//! 被控端连接入口：首条消息分流、认证握手、控制循环（spec §3、§4.1–§4.3；py:1128–1215）。

use std::io::{self, Read, Write};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use crate::clock::Clock;
use crate::desktop::DesktopRegistry;
use crate::fs::Fs;
use crate::lockout::Lockout;
use crate::platform::Platform;
use crate::tokens::Tokens;

/// 一条已建立（TLS 已握手）的连接。net 为 TLS 流实现它，测试为内存管道实现它。
pub trait Conn: Read + Write + Send {
    /// 设置读写超时（spec §4.2）；`None` 表示不超时。
    fn set_timeout(&mut self, d: Option<Duration>) -> io::Result<()>;
}

/// 被控端启动参数（对应 `serve` 的命令行开关）。
#[derive(Debug, Clone)]
pub struct ServerConfig {
    pub password: String,
    pub root: Option<PathBuf>,
    pub no_exec: bool,
    pub read_only: bool,
    /// 回给控制端的 `app` 版本串。
    pub app_version: String,
}

/// 所有连接共享的被控端状态。
pub struct ServerCtx {
    pub config: ServerConfig,
    pub fs: Arc<dyn Fs>,
    pub platform: Arc<Platform>,
    pub clock: Arc<dyn Clock>,
    pub tokens: Tokens,
    pub lockout: Lockout,
    pub desktop: DesktopRegistry,
    /// 进程启动时的工作目录（无 root 时会话从这里开始）。
    pub process_cwd: PathBuf,
}

impl std::fmt::Debug for ServerCtx {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ServerCtx")
            .field("config", &"<redacted>")
            .finish_non_exhaustive()
    }
}

/// 处理一条新连接直到结束。`peer` 是来源标识（IP 字符串；经中继为 `"relay"`）。
/// 首条消息含 `op` → 控制连接（必须是 `auth1`）；否则 → 数据连接，交给 [`crate::data::handle`]。
/// 出错只记日志、关闭连接，不向上抛。
pub fn handle_connection(ctx: &ServerCtx, conn: &mut dyn Conn, peer: &str) {
    unimplemented!("WP2：参 spec §3、§4")
}

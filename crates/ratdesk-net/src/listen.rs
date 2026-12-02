//! 被控端监听：接受 TCP → IP 白名单 → TLS 握手 → 每条连接一个线程交给
//! `ratdesk_core::server::handle_connection`（py:1225–1347）。可选同时向中继注册（[`crate::relay::target_loop`]）。

use std::net::SocketAddr;
use std::sync::Arc;

use ratdesk_core::server::ServerCtx;

/// 监听选项（对应 `serve` 的网络相关开关）。
#[derive(Debug, Clone)]
pub struct ListenOptions {
    pub bind: SocketAddr,
    /// IP 白名单（CIDR 文本，格式照 py `--allow`）；空表示不限。
    pub allow: Vec<String>,
    /// 中继地址 `host[:port[:password]]`；`None` 不注册。
    pub relay: Option<String>,
}

/// 阻塞运行直到监听失败。端口被占用要响亮失败并给出可读原因。
pub fn serve(
    ctx: Arc<ServerCtx>,
    opts: ListenOptions,
    tls: Arc<rustls::ServerConfig>,
) -> std::io::Result<()> {
    unimplemented!("WP3：参 py:1225")
}

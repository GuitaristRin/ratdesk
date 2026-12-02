//! 中继：服务器端（部署在公网 VPS）与被控端注册循环（spec §7；py:1534–1758）。
//! 中继只转发字节，看不到 TLS 内容。

use std::net::SocketAddr;
use std::sync::Arc;

use ratdesk_core::server::ServerCtx;

/// 运行中继服务器。`password` 为 `None` 时任何人都能用——调用方必须显式确认（`--insecure-relay`）。
/// client 暂存 15 s 等 target 来 dial；桥接后双向泵字节，任一侧断开就两侧都关。
pub fn relay_server(bind: SocketAddr, password: Option<String>) -> std::io::Result<()> {
    unimplemented!("WP3：参 py:1534")
}

/// 被控端向中继注册并等 dial 通知；每个 dial 起一个线程，以 TLS 服务端身份握手后
/// 交给 `handle_connection`，peer 记作 `"relay"`。断线 10 s 后重连，永不返回。
pub fn target_loop(
    ctx: Arc<ServerCtx>,
    relay_addr: String,
    ident: String,
    tls: Arc<rustls::ServerConfig>,
) {
    unimplemented!("WP3：参 py:1722")
}

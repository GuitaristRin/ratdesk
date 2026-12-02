//! rustls 配置与 TLS 连接包装。控制端不做 CA 校验，改用指纹（spec §1）。

use std::net::TcpStream;
use std::sync::Arc;

use crate::cert::CertBundle;

/// TLS 上的一条连接，实现 `ratdesk_core::server::Conn`。
#[derive(Debug)]
pub enum TlsConn {
    Server(rustls::StreamOwned<rustls::ServerConnection, TcpStream>),
    Client(rustls::StreamOwned<rustls::ClientConnection, TcpStream>),
}

/// 被控端配置：TLS 1.2+，用已加载的证书。
pub fn server_config(cert: &CertBundle) -> std::io::Result<Arc<rustls::ServerConfig>> {
    unimplemented!("WP3")
}

/// 控制端配置：接受任何证书，握手后由调用方取对端证书算指纹再做 TOFU。
pub fn client_config() -> Arc<rustls::ClientConfig> {
    unimplemented!("WP3：自定义 ServerCertVerifier，仍须校验握手签名")
}

/// 对 TCP 设 TCP_NODELAY（spec §1；py:1400）。
/// Python 还把收发缓冲设成 4 MiB，但 std 没有这个接口：要么批准 `socket2`，要么放进 platform 用 unsafe。
/// **待决定**（见工作包 WP3），决定之前只设 NODELAY，并在 WP3 报告里给出吞吐对比。
pub fn tune(tcp: &TcpStream) -> std::io::Result<()> {
    unimplemented!("WP3：参 py:1400")
}

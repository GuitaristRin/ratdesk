//! 被控端监听：接受 TCP → IP 白名单 → TLS 握手 → 每条连接一个线程交给
//! `ratdesk_core::server::handle_connection`（py:1225–1347）。可选同时向中继注册（[`crate::relay::target_loop`]）。

use std::io;
use std::net::{IpAddr, SocketAddr, TcpListener};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use ratdesk_core::server::{ServerCtx, handle_connection};

use crate::tls::TlsConn;

/// 监听选项（对应 `serve` 的网络相关开关）。
#[derive(Debug, Clone)]
pub struct ListenOptions {
    pub bind: SocketAddr,
    /// IP 白名单（CIDR 文本，格式照 py `--allow`）；空表示不限。
    pub allow: Vec<String>,
    /// 中继地址 `host[:port[:password]]`；`None` 不注册。
    pub relay: Option<String>,
    /// 注册到中继时使用的 6 位目标机 ID。
    pub ident: String,
}

/// 阻塞运行直到监听失败。端口被占用要响亮失败并给出可读原因。
pub fn serve(
    ctx: Arc<ServerCtx>,
    opts: ListenOptions,
    tls: Arc<rustls::ServerConfig>,
) -> io::Result<()> {
    let listener = TcpListener::bind(opts.bind)
        .map_err(|e| io::Error::new(e.kind(), format!("端口 {} 无法监听（{e}）", opts.bind)))?;

    if let Some(relay) = opts.relay.clone() {
        let ctx = ctx.clone();
        let tls = tls.clone();
        let ident = opts.ident.clone();
        thread::spawn(move || crate::relay::target_loop(ctx, relay, ident, tls));
    }

    for incoming in listener.incoming() {
        let tcp = match incoming {
            Ok(tcp) => tcp,
            Err(e) => {
                eprintln!("接受连接失败: {e}");
                continue;
            }
        };
        let peer = match tcp.peer_addr() {
            Ok(peer) => peer,
            Err(_) => continue,
        };
        if !allowed(&opts.allow, peer.ip()) {
            eprintln!("拒绝连接：{} 不在 --allow 白名单", peer.ip());
            continue;
        }
        let ctx = ctx.clone();
        let tls = tls.clone();
        thread::spawn(move || {
            let _ = tcp.set_read_timeout(Some(Duration::from_secs(30)));
            let connection = match rustls::ServerConnection::new(tls) {
                Ok(connection) => connection,
                Err(e) => {
                    eprintln!("TLS 服务端配置失败: {e}");
                    return;
                }
            };
            let mut stream = rustls::StreamOwned::new(connection, tcp);
            if let Err(e) = stream.conn.complete_io(&mut stream.sock) {
                eprintln!("TLS 握手失败 {}: {e}", peer.ip());
                return;
            }
            let mut conn = TlsConn::Server(stream);
            handle_connection(&ctx, &mut conn, &peer.ip().to_string());
        });
    }
    Ok(())
}

fn allowed(allow: &[String], ip: IpAddr) -> bool {
    if allow.is_empty() {
        return true;
    }
    allow.iter().any(|entry| cidr_contains(entry, ip))
}

fn cidr_contains(spec: &str, ip: IpAddr) -> bool {
    let Ok(parsed) = spec.trim().parse::<IpAddr>() else {
        let Some((addr, prefix)) = spec.trim().split_once('/') else {
            return false;
        };
        let Ok(addr) = addr.parse::<IpAddr>() else {
            return false;
        };
        let Ok(prefix) = prefix.parse::<u32>() else {
            return false;
        };
        return match (addr, ip) {
            (IpAddr::V4(base), IpAddr::V4(ip)) if prefix <= 32 => {
                let mask = if prefix == 0 {
                    0
                } else {
                    u32::MAX << (32 - prefix)
                };
                u32::from(base) & mask == u32::from(ip) & mask
            }
            (IpAddr::V6(base), IpAddr::V6(ip)) if prefix <= 128 => {
                let mask = if prefix == 0 {
                    0
                } else {
                    u128::MAX << (128 - prefix)
                };
                u128::from(base) & mask == u128::from(ip) & mask
            }
            _ => false,
        };
    };
    parsed == ip
}

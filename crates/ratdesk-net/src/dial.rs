//! 控制端拨号：直连 `host:port`，或经中继按目标机 ID（spec §7）。实现 `ratdesk_core::client::Dialer`。

use std::io;
use std::net::{TcpStream, ToSocketAddrs};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use ratdesk_core::client::Dialer;
use ratdesk_core::server::Conn;
use ratdesk_proto::relay::{Hello, Reply, Role};

use crate::tls::{connect_tls, tune};

/// 直连。
#[derive(Debug, Clone)]
pub struct DirectDialer {
    pub host: String,
    pub port: u16,
    pub known_hosts: PathBuf,
    /// 首次见到的指纹是否直接信任（GUI 会先询问用户）。
    pub trust_new: bool,
    pub fingerprint: Arc<Mutex<Option<String>>>,
}

/// 经中继：`relay` 格式 `host[:port[:password]]`（py:1431）。
#[derive(Debug, Clone)]
pub struct RelayDialer {
    pub relay_host: String,
    pub relay_port: u16,
    pub relay_password: Option<String>,
    /// 目标机 ID（大写 6 位）。
    pub ident: String,
    pub known_hosts: PathBuf,
    pub trust_new: bool,
    pub fingerprint: Arc<Mutex<Option<String>>>,
}

/// 解析 `host[:port[:password]]`；端口缺省 47780，密码不能含冒号（py:1431）。
pub fn parse_relay(addr: &str) -> Option<(String, u16, Option<String>)> {
    let parts: Vec<&str> = addr.split(':').collect();
    if parts.is_empty() || parts.len() > 3 || parts[0].is_empty() {
        return None;
    }
    let host = parts[0].to_owned();
    let port = match parts.get(1).filter(|part| !part.is_empty()) {
        Some(port) => port.parse().ok()?,
        None => ratdesk_proto::DEFAULT_RELAY_PORT,
    };
    let password = parts
        .get(2)
        .filter(|part| !part.is_empty())
        .map(|part| (*part).to_owned());
    Some((host, port, password))
}

/// 探测主机是否在线：直连只做 TCP 连接；中继发 `ping`（py:1496）。认证失败按离线处理。
pub fn probe_direct(host: &str, port: u16) -> bool {
    let Ok(addrs) = (host, port).to_socket_addrs() else {
        return false;
    };
    addrs
        .into_iter()
        .any(|addr| TcpStream::connect_timeout(&addr, Duration::from_millis(2500)).is_ok())
}

impl Dialer for DirectDialer {
    fn dial(&self) -> io::Result<Box<dyn Conn>> {
        let tcp = TcpStream::connect((self.host.as_str(), self.port))?;
        let label = format!("{}:{}", self.host, self.port);
        let (conn, fingerprint) =
            connect_tls(tcp, &self.known_hosts, &label, &self.host, self.trust_new)?;
        *lock(&self.fingerprint) = Some(fingerprint);
        Ok(Box::new(conn))
    }

    fn fingerprint(&self) -> Option<String> {
        lock(&self.fingerprint).clone()
    }
}

impl Dialer for RelayDialer {
    fn dial(&self) -> io::Result<Box<dyn Conn>> {
        let mut tcp = TcpStream::connect((self.relay_host.as_str(), self.relay_port))?;
        tune(&tcp)?;
        let session = random_session();
        let hello = Hello {
            role: Role::Client,
            id: self.ident.clone(),
            session: session.clone(),
            auth: ratdesk_proto::auth::relay_auth(
                self.relay_password.as_deref(),
                "client",
                &session,
                &self.ident,
            ),
        };
        ratdesk_proto::relay::write_line(&mut tcp, &hello).map_err(io::Error::other)?;
        let line = ratdesk_proto::relay::read_line(&mut tcp).map_err(io::Error::other)?;
        let reply: Reply = serde_json::from_str(&line)
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
        if reply.ok != Some(true) {
            return Err(io::Error::other(format!(
                "中继连接失败: {}",
                reply.error.unwrap_or_else(|| "未知".into())
            )));
        }

        let label = format!(
            "relay:{}@{}:{}",
            self.ident, self.relay_host, self.relay_port
        );
        let (conn, fingerprint) = connect_tls(
            tcp,
            &self.known_hosts,
            &label,
            &self.relay_host,
            self.trust_new,
        )?;
        *lock(&self.fingerprint) = Some(fingerprint);
        Ok(Box::new(conn))
    }

    fn fingerprint(&self) -> Option<String> {
        lock(&self.fingerprint).clone()
    }
}

fn random_session() -> String {
    let mut raw = [0u8; 8];
    getrandom::fill(&mut raw).expect("系统随机数不可用");
    ratdesk_proto::hex::encode(&raw)
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

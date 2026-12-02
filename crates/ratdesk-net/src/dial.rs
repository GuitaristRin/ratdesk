//! 控制端拨号：直连 `host:port`，或经中继按目标机 ID（spec §7）。实现 `ratdesk_core::client::Dialer`。

use std::path::PathBuf;

/// 直连。
#[derive(Debug, Clone)]
pub struct DirectDialer {
    pub host: String,
    pub port: u16,
    pub known_hosts: PathBuf,
    /// 首次见到的指纹是否直接信任（GUI 会先询问用户）。
    pub trust_new: bool,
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
}

/// 解析 `host[:port[:password]]`；端口缺省 47780，密码不能含冒号（py:1431）。
pub fn parse_relay(addr: &str) -> Option<(String, u16, Option<String>)> {
    unimplemented!("WP3：参 py:1431")
}

/// 探测主机是否在线：直连只做 TCP 连接；中继发 `ping`（py:1496）。认证失败按离线处理。
pub fn probe_direct(host: &str, port: u16) -> bool {
    unimplemented!("WP3：参 py:1496")
}

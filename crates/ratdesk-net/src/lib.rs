//! TLS（复用 `~/.ratdesk` 已有证书、TOFU 校验）、监听与接入、直连 / 中继拨号、中继服务器。
//!
//! 只做「把字节流变成已认证的 TLS [`ratdesk_core::server::Conn`]」，协议状态机在 `ratdesk-core`。
//!
//! **状态：骨架（WP3 未实现）**，参 `docs/proposed/2026-12-02-work-packages.md`。
#![forbid(unsafe_code)]
// 骨架期：桩函数不使用参数。WP3 完成后删掉这一行，并保证 clippy 仍零告警。
#![allow(unused_variables)]

pub mod cert;
pub mod dial;
pub mod listen;
pub mod relay;
pub mod tls;
pub mod tofu;

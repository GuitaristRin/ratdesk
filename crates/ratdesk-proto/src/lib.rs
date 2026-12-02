//! RatDesk 线路协议 v2：帧、消息、桌面帧编解码、认证密码学。
//!
//! 只依赖 `Read`/`Write`，不碰网络、文件和 OS；行为以 `spec/protocol.md` 为准。
//! 验收：`tests/vectors.rs` 对照 `spec/vectors/v2.json`（只读夹具）。
//!
//! **状态：骨架（WP1 未实现）。** 标 `unimplemented!` 的函数由 WP1 填充，
//! 参 `docs/proposed/2026-12-02-work-packages.md`。
#![forbid(unsafe_code)]
// 骨架期：桩函数不使用参数（ptr_arg 也因此误报）。WP1 完成后删掉这一行，并保证 clippy 仍零告警。
#![allow(unused_variables, clippy::ptr_arg)]

pub mod auth;
pub mod batch;
pub mod desktop;
pub mod error;
pub mod hex;
pub mod msg;
pub mod ranges;
pub mod relay;
pub mod wire;

pub use error::{ProtoError, Result};

/// 协议版本；只能随 `spec/protocol.md` 一起改（改动属于破坏性变更）。
pub const PROTO_VER: u32 = 2;
/// 被控端默认端口（spec §1）。
pub const DEFAULT_PORT: u16 = 47777;
/// 中继默认端口（spec §1）。
pub const DEFAULT_RELAY_PORT: u16 = 47780;

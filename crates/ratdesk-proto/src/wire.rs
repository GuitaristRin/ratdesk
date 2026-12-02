//! 消息帧：`u32 BE 长度 + 负载`（spec §2）。

use std::io::{Read, Write};

use crate::Result;

/// 控制消息上限：64 MiB（spec §2，与 Python `MSG_MAX` 一致）。
pub const MSG_MAX: u32 = 64 * 1024 * 1024;

/// 读一个帧的负载；长度超过 `max` 返回 [`crate::ProtoError::TooLarge`]，
/// 读到一半对端关闭返回 [`crate::ProtoError::Closed`]。长度为 0 时返回空 `Vec`。
pub fn read_packet<R: Read>(r: &mut R, max: u32) -> Result<Vec<u8>> {
    unimplemented!("WP1：参 spec §2")
}

/// 写一个帧（长度头 + 负载），调用方负责 flush。
pub fn write_packet<W: Write>(w: &mut W, payload: &[u8]) -> Result<()> {
    unimplemented!("WP1：参 spec §2")
}

/// 读一条 JSON 消息；空负载解码为空对象 `{}`；负载不是 JSON 对象时报错。
pub fn read_json<R: Read>(r: &mut R) -> Result<serde_json::Map<String, serde_json::Value>> {
    unimplemented!("WP1：参 spec §2")
}

/// 把可序列化的值编码为 UTF-8 JSON（中文不转义）后写成一个帧。
pub fn write_json<W: Write, T: serde::Serialize + ?Sized>(w: &mut W, msg: &T) -> Result<()> {
    unimplemented!("WP1：参 spec §2")
}

//! 中继握手：明文的一行 JSON + `\n`，单行上限 64 KiB（spec §7）。

use std::io::{Read, Write};

use serde::{Deserialize, Serialize};

use crate::Result;

/// 单行上限（spec §7）。
pub const LINE_MAX: usize = 64 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    Target,
    Client,
    Dial,
    Ping,
}

/// 发给中继的第一行。未用到的字段按空串处理（参与 HMAC 时也是空串）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Hello {
    pub role: Role,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub id: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub session: String,
    #[serde(default)]
    pub auth: String,
}

/// 中继的回应行，以及 target 长连接上下发的 `{"op":"dial","session":..}`。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Reply {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ok: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub online: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub op: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub session: Option<String>,
}

/// 逐字节读到 `\n`（不含），超过 [`LINE_MAX`] 报错。
/// 必须逐字节读：换行之后的字节属于随后的 TLS 流，不能被缓冲吞掉。
pub fn read_line<R: Read>(r: &mut R) -> Result<String> {
    unimplemented!("WP1：参 spec §7")
}

/// 写一行 JSON + `\n`。
pub fn write_line<W: Write, T: Serialize>(w: &mut W, msg: &T) -> Result<()> {
    unimplemented!("WP1：参 spec §7")
}

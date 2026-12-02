//! 批量传输的条目头：`u32 BE 名长 + utf8 rel + u64 BE size`，名长 0 表示结束（spec §5）。

use std::io::{Read, Write};

use crate::Result;

/// rel 的字节长度上限（spec §5）。
pub const REL_MAX: u32 = 4096;

/// 写一个条目头；调用方随后写 `size` 个字节的文件内容。
pub fn write_entry_header<W: Write>(w: &mut W, rel: &str, size: u64) -> Result<()> {
    unimplemented!("WP1：参 spec §5")
}

/// 写结束标记（`u32 0`）。
pub fn write_eof<W: Write>(w: &mut W) -> Result<()> {
    unimplemented!("WP1：参 spec §5")
}

/// 读一个条目头；读到结束标记返回 `Ok(None)`。名长超过 [`REL_MAX`] 或不是 UTF-8 时报错。
pub fn read_entry_header<R: Read>(r: &mut R) -> Result<Option<(String, u64)>> {
    unimplemented!("WP1：参 spec §5")
}

/// 校验并规范化相对路径：`\` 转成 `/`、去掉首尾 `/`；
/// 任何一段为空、等于 `..` 或含 `:` 都拒绝（spec §5）。返回规范化后的各段。
pub fn validate_rel(rel: &str) -> Result<Vec<String>> {
    unimplemented!("WP1：参 spec §5")
}

//! 数据连接处理：put / get / batch_put / batch_get / speed（spec §5；py:984–1125）。
//! 桌面两条连接转交 [`crate::desktop`]。

use ratdesk_proto::msg::DataHello;

use crate::server::{Conn, ServerCtx};

/// 文件读写的分块大小（py:64 `CHUNK`）。
pub const CHUNK: usize = 4 * 1024 * 1024;

/// 处理一条数据连接。`hello` 是已读出的首条消息。令牌无效时直接返回（调用方关闭连接，不回应）。
pub fn handle(ctx: &ServerCtx, conn: &mut dyn Conn, peer: &str, hello: DataHello) {
    unimplemented!("WP2：参 spec §5")
}

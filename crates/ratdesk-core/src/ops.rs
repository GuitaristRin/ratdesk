//! 控制连接上的操作分派（spec §4.3、§4.4；py:667–978、py:1174–1210）。

use serde_json::{Map, Value};

use crate::server::ServerCtx;
use crate::session::Session;

/// `--no-exec` 时拒绝的操作（spec §4.4 门控 NX；py:1184）。
pub const NOEXEC_OPS: &[&str] = &[
    "exec",
    "screen",
    "msg",
    "clip_get",
    "clip_set",
    "desktop",
    "desktop_begin",
];
/// `--read-only` 时拒绝的操作（门控 RO）。
pub const READONLY_OPS: &[&str] = &["put_file", "put_batch", "mkdir", "mkdirs", "del"];

/// 处理一条已认证的请求，返回响应对象（总含 `ok`）。
/// - `op` 先转小写；未知 op、门控拒绝、执行出错都返回 `{"ok":false,"error":..}`，不断开连接。
/// - 错误文案按 Python 的分类：找不到 / 权限不足 / `类型: 消息`。
/// - `auth1`/`auth2`/`bye` 由 [`crate::server`] 处理，不会进到这里。
pub fn dispatch(
    ctx: &ServerCtx,
    sess: &mut Session,
    op: &str,
    args: &Map<String, Value>,
) -> Map<String, Value> {
    unimplemented!("WP2：参 spec §4.4")
}

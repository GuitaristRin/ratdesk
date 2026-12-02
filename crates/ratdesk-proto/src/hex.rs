//! 小写 hex 编解码（协议里的 nc / salt / proof / token / 指纹都是小写 hex）。

/// 编码为小写 hex。
pub fn encode(bytes: &[u8]) -> String {
    unimplemented!("WP1：小写 hex 编码")
}

/// 解码 hex（大小写都接受）；长度为奇数或含非 hex 字符时返回 `None`。
pub fn decode(s: &str) -> Option<Vec<u8>> {
    unimplemented!("WP1：hex 解码")
}

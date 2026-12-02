//! 画质档与缩放策略（spec §6.1）。这些是被控端内部策略，不是线路契约。

use ratdesk_proto::msg::{Monitor, Quality};

/// 帧率上限（py:1915）。
pub const FPS_MAX: u32 = 30;

/// 画质档参数。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Preset {
    /// 固定缩放；`auto` 为 1，实际缩放由自适应决定。
    pub scale: u8,
    pub fps_max: u32,
    pub zlib_level: u32,
}

/// 各档参数（py:1920）。
pub fn preset(q: Quality) -> Preset {
    unimplemented!("WP4：参 spec §6.1 表")
}

/// `desktop_begin` 的 `max_scale`：主屏宽 > `view_w × 1.4` 时取 `min(4, ceil(主屏宽 / view_w))`，否则 1；
/// `view_w == 0` 表示控制端没传，取 1（py:891–905）。「主屏宽」取所有显示器里最大的 w。
pub fn max_scale(view_w: u32, monitors: &[Monitor]) -> u8 {
    unimplemented!("WP4：参 spec §6.1")
}

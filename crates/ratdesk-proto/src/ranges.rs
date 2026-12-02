//! 文件分段规则（spec §4.5）。

/// 分段的最小粒度：每段至少 8 MiB（决定段数上限）。
pub const RANGE_UNIT: u64 = 8 * 1024 * 1024;

/// 把 `size` 字节拆成最多 `k` 段，返回 `(offset, len)`；`size == 0` 返回 `[(0, 0)]`。
/// 必须和 Python `split_ranges` 逐项一致（黄金向量 `split_ranges`）。
pub fn split_ranges(size: u64, k: u32) -> Vec<(u64, u64)> {
    unimplemented!("WP1：参 spec §4.5")
}

/// 控制端自动选择的并发流数（spec §4.5）。
pub fn auto_streams(size: u64) -> u32 {
    unimplemented!("WP1：参 spec §4.5")
}

//! 远程桌面 stream 连接上的二进制包：帧头、数据块、矩形回填（spec §6.2）。

use crate::Result;

/// 帧头首字节。
pub const FRAME_TAG: u8 = 0x02;
/// 发送方默认分块大小（发送方策略，接收方不得依赖，spec §6.2）。
pub const DESKTOP_CHUNK: usize = 128 * 1024;
/// 每像素字节数（BGRX）。
pub const BPP: usize = 4;

/// 帧空间里的矩形。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rect {
    pub x: u16,
    pub y: u16,
    pub w: u16,
    pub h: u16,
}

impl Rect {
    /// 该矩形的 BGRX 像素字节数。
    pub fn byte_len(&self) -> usize {
        usize::from(self.w) * usize::from(self.h) * BPP
    }
}

/// 帧头（spec §6.2）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FrameHeader {
    pub sw: u16,
    pub sh: u16,
    /// flags bit0。
    pub full: bool,
    pub scale: u8,
    pub rects: Vec<Rect>,
    pub nchunk: u32,
    pub raw_total: u32,
}

impl FrameHeader {
    /// 编码为帧负载（含首字节 0x02，不含外层 u32 长度）。
    pub fn encode(&self) -> Vec<u8> {
        unimplemented!("WP1：参 spec §6.2")
    }

    /// 从帧负载解码；首字节不是 0x02、长度和 nrect 对不上时报错。
    /// 还要校验 `raw_total == Σ rect.byte_len()`，不符就报错。
    pub fn decode(payload: &[u8]) -> Result<Self> {
        unimplemented!("WP1：参 spec §6.2")
    }
}

/// stream 连接上一条帧负载的分类（按首字节，spec §6.2）。
#[derive(Debug)]
pub enum StreamPacket {
    /// 首字节 `{`：JSON 通知。
    Notice(crate::msg::StreamNotice),
    /// 首字节 0x02：帧头，随后有 `nchunk` 个数据块。
    Frame(FrameHeader),
}

/// 按首字节分类一条 stream 负载。未知首字节报错；未知的 JSON `op` 不报错，
/// 解成 [`crate::msg::StreamNotice::Unknown`]（向后兼容）。
pub fn classify(payload: &[u8]) -> Result<StreamPacket> {
    unimplemented!("WP1：参 spec §6.2")
}

/// 编码一个数据块负载：`u32 comp_len | u32 raw_len | data`。
/// zlib（`level`）压缩后若 `>= raw.len() * 0.9` 就发原始数据（与 Python 发送方一致）。
pub fn encode_chunk(raw: &[u8], level: u32) -> Vec<u8> {
    unimplemented!("WP1：参 spec §6.2")
}

/// 解一个数据块负载，把原始字节追加到 `out`；`comp_len == raw_len` 表示未压缩。
/// 解压后长度不等于 `raw_len` 时报错。
pub fn decode_chunk(payload: &[u8], out: &mut Vec<u8>) -> Result<()> {
    unimplemented!("WP1：参 spec §6.2")
}

/// 一帧的元信息（帧头里除矩形和分块计数以外的部分）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FrameMeta {
    pub sw: u16,
    pub sh: u16,
    pub scale: u8,
    pub full: bool,
}

/// 把整帧编码成要依次发送的帧负载：`[帧头, 块 1, 块 2, ...]`，按 `chunk` 字节切块。
/// `raw` 是各矩形依次按行主序紧凑排列的 BGRX 像素。
pub fn encode_frame(
    meta: FrameMeta,
    rects: &[Rect],
    raw: &[u8],
    level: u32,
    chunk: usize,
) -> Vec<Vec<u8>> {
    unimplemented!("WP1：参 spec §6.2")
}

/// 把 `raw`（各矩形紧凑像素，按 `rects` 顺序）回填到 `sw × sh` 的 BGRX 缓冲。
/// 矩形越界或 `raw` 长度不符时报错，缓冲保持不变。
pub fn apply_rects(buf: &mut [u8], sw: u16, sh: u16, rects: &[Rect], raw: &[u8]) -> Result<()> {
    unimplemented!("WP1：参 spec §6.2")
}

/// 从 `stride` 字节每行的 BGRX 缓冲里，按行把一个矩形拷成紧凑块，追加到 `out`。
pub fn extract_rect(buf: &[u8], stride: usize, r: Rect, out: &mut Vec<u8>) {
    unimplemented!("WP1：参 spec §6.2")
}

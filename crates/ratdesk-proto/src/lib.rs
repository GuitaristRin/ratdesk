//! RatDesk 线路协议 v2：帧、消息、桌面帧编解码、认证密码学。
//!
//! 只依赖 `Read`/`Write`，不碰网络、文件和 OS；行为以 `spec/protocol.md` 为准。
//! 当前是 M0 骨架，尚未实现。
#![forbid(unsafe_code)]

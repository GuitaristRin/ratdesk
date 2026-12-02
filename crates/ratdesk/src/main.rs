//! RatDesk 单二进制入口（serve / connect / relay）。当前是 M0 骨架，尚未实现。
#![forbid(unsafe_code)]

use std::process::ExitCode;

fn main() -> ExitCode {
    eprintln!(
        "ratdesk (Rust) {}: 尚未实现，请暂用 pc/ratdesk.py",
        env!("CARGO_PKG_VERSION")
    );
    ExitCode::FAILURE
}

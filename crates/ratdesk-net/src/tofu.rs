//! 控制端 TOFU：`~/.ratdesk/known_hosts.json`（spec §1.1、§8；py:1369–1398）。
//! 文件格式是持久化契约：WP3 先按 py:1369 整理进 spec §8，再实现。

use std::io;
use std::path::Path;

/// 校验结论。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Verdict {
    /// 首次见到，已记录。
    FirstSeen,
    /// 与记录一致。
    Match,
    /// 与记录不一致（可能中间人，也可能对端重装）：由调用方决定是否继续。
    Mismatch { recorded: String },
}

/// 按 `label`（主机标识，格式照 Python）校验并按需记录指纹。
pub fn check(
    known_hosts: &Path,
    label: &str,
    fingerprint: &str,
    trust_new: bool,
) -> io::Result<Verdict> {
    unimplemented!("WP3：参 py:1369")
}

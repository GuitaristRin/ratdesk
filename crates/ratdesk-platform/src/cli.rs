//! 无图形会话时的 `System` 实现：只有 exec 和 info；截图 / 消息框返回 `Unsupported`（照实上报，不假装成功）。

/// 无桌面环境的系统能力。
#[derive(Debug, Default, Clone, Copy)]
pub struct CliSystem;

// WP2：impl ratdesk_core::platform::System for CliSystem。

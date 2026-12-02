//! 认证密码学：口令派生、双向 HMAC 证明、中继摘要、证书指纹与目标机 ID（spec §1.1、§4.1、§7）。

/// PBKDF2 迭代次数（spec §4.1）。
pub const PBKDF_ITERS: u32 = 200_000;
/// nc 和 salt 都是 16 字节随机数（spec §4.1）。
pub const NONCE_LEN: usize = 16;

/// `PBKDF2-HMAC-SHA256(utf8(password), salt, 200000, 32)`。
pub fn derive_key(password: &str, salt: &[u8]) -> [u8; 32] {
    unimplemented!("WP1：参 spec §4.1")
}

/// 控制端证明：`hex(HMAC(key, "ratdesk-c" ‖ nc ‖ salt))`。
pub fn proof_client(key: &[u8; 32], nc: &[u8], salt: &[u8]) -> String {
    unimplemented!("WP1：参 spec §4.1")
}

/// 被控端证明：`hex(HMAC(key, "ratdesk-s" ‖ salt ‖ nc))`。
pub fn proof_server(key: &[u8; 32], salt: &[u8], nc: &[u8]) -> String {
    unimplemented!("WP1：参 spec §4.1")
}

/// 常数时间比较两个 hex 证明（大小写不敏感）。长度不同直接返回 false。
pub fn proof_eq(expected_hex: &str, got_hex: &str) -> bool {
    unimplemented!("WP1：常数时间比较")
}

/// 中继摘要：密码为 `None` 或空串时返回空串；
/// 否则 `hex(HMAC-SHA256(utf8(password), utf8(role|session|id)))`（spec §7）。
pub fn relay_auth(password: Option<&str>, role: &str, session: &str, id: &str) -> String {
    unimplemented!("WP1：参 spec §7")
}

/// 证书指纹：`hex(sha256(cert_der))`，小写（spec §1.1）。
pub fn fingerprint(cert_der: &[u8]) -> String {
    unimplemented!("WP1：参 spec §1.1")
}

/// 目标机 ID：`upper(hex(sha256("ratdesk-id:" + fp))[..6])`（spec §1.1）。
pub fn ident_from_fp(fp_hex: &str) -> String {
    unimplemented!("WP1：参 spec §1.1")
}

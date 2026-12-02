//! 被控端证书：`~/.ratdesk/server_cert.pem` + `server_key.pem`（spec §8）。
//! **已有就原样读取，绝不重新生成**——重新生成会改变指纹和目标机 ID（spec §1.1）。

use std::io;
use std::path::Path;

/// 已加载的证书与私钥。
#[derive(Debug)]
pub struct CertBundle {
    pub cert_der: Vec<u8>,
    /// PKCS#1（Python 端写出的 `RSA PRIVATE KEY`）或 PKCS#8（rcgen 新生成）DER。
    pub key_der: Vec<u8>,
    /// `ratdesk_proto::auth::fingerprint(cert_der)`。
    pub fingerprint: String,
}

/// 从数据目录读取证书；两个文件都不存在时才用 rcgen 生成新的（私钥文件权限尽量收紧）。
/// 只有一个文件存在属于损坏状态：报错，不覆盖。
pub fn load_or_create(data_dir: &Path) -> io::Result<CertBundle> {
    unimplemented!("WP3：参 spec §8、py:382")
}

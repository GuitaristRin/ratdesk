//! WP3 的小单元：中继地址解析、TOFU 记录、证书生成/复用。
#![allow(clippy::unwrap_used)]

use std::fs;
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

use ratdesk_net::cert::load_or_create;
use ratdesk_net::dial::parse_relay;
use ratdesk_net::tls::server_config;
use ratdesk_net::tofu::{Verdict, check};

fn temp_dir(name: &str) -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_nanos();
    let dir = std::env::temp_dir().join(format!("ratdesk-{name}-{nanos}"));
    fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn relay_address_parsing() {
    assert_eq!(
        parse_relay("example.com"),
        Some(("example.com".into(), 47780, None))
    );
    assert_eq!(
        parse_relay("example.com:1234"),
        Some(("example.com".into(), 1234, None))
    );
    assert_eq!(
        parse_relay("example.com:1234:pw"),
        Some(("example.com".into(), 1234, Some("pw".into())))
    );
    assert_eq!(
        parse_relay("example.com::pw"),
        Some(("example.com".into(), 47780, Some("pw".into())))
    );
    assert_eq!(parse_relay(""), None);
    assert_eq!(parse_relay("host:notaport"), None);
    assert_eq!(parse_relay("a:b:c:d"), None);
}

#[test]
fn tofu_first_seen_match_and_mismatch() {
    let dir = temp_dir("tofu");
    let path = dir.join("known_hosts.json");
    assert_eq!(
        check(&path, "1.2.3.4:47777", "aa", true).unwrap(),
        Verdict::FirstSeen
    );
    assert_eq!(
        check(&path, "1.2.3.4:47777", "aa", true).unwrap(),
        Verdict::Match
    );
    assert_eq!(
        check(&path, "1.2.3.4:47777", "bb", true).unwrap(),
        Verdict::Mismatch {
            recorded: "aa".into()
        }
    );
    assert!(check(&path, "new:1", "cc", false).is_err());
    let _ = fs::remove_dir_all(dir);
}

#[test]
fn cert_generation_is_stable() {
    let dir = temp_dir("cert");
    let first = load_or_create(&dir).unwrap();
    assert_eq!(first.fingerprint.len(), 64);
    assert!(dir.join("server_cert.pem").exists());
    assert!(dir.join("server_key.pem").exists());
    let second = load_or_create(&dir).unwrap();
    assert_eq!(first.cert_der, second.cert_der);
    assert_eq!(first.key_der, second.key_der);
    assert_eq!(first.fingerprint, second.fingerprint);
    let config = server_config(&first).unwrap();
    assert_eq!(config.max_early_data_size, 0);
    let _ = fs::remove_dir_all(dir);
}

#[test]
fn server_does_not_issue_session_tickets() {
    // 参考实现把 `ctx.num_tickets` 设成 0（py:1289）：控制端的数据连接发完就关、不读回，
    // 留在它接收缓冲里的票据会让关闭变成复位，被控端还没读走的数据就丢了（上传丢尾）。
    // 实测 Python 控制端连 Rust 被控端：不关会话恢复时 5 字节的上传都会传成 0 字节。
    let dir = temp_dir("cert-tickets");
    let cert = load_or_create(&dir).unwrap();
    let config = server_config(&cert).unwrap();
    assert_eq!(
        config.send_tls13_tickets, 0,
        "被控端不能发 TLS 1.3 会话票据"
    );
    let _ = fs::remove_dir_all(dir);
}

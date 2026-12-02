//! 帧层行为与消息兼容性（spec §2、§5、§6、§7）。
//! 纯 serde 声明的测试现在就跑；依赖桩函数的标 `#[ignore = "WP1 未实现"]`，WP1 完成时删掉。
// 测试辅助函数不是 #[test]，clippy.toml 的 allow-unwrap-in-tests 管不到它们。
#![allow(clippy::unwrap_used)]

use ratdesk_proto::msg::{Auth1, DataHello, InputEvent, Quality, StreamNotice};
use ratdesk_proto::{ProtoError, batch, relay, wire};
use std::io::Cursor;

#[test]
fn auth1_from_android_ignores_unknown_fields() {
    let j = r#"{"op":"auth1","nc":"00","ver":2,"app":"android-0.5","extra":1}"#;
    let a: Auth1 = serde_json::from_str(j).unwrap();
    assert_eq!((a.ver, a.app.as_str()), (2, "android-0.5"));
}

#[test]
fn data_hello_has_no_op_key() {
    let h = DataHello {
        token: "ab".into(),
        mode: Some("desktop_stream".into()),
        ..Default::default()
    };
    let v = serde_json::to_value(&h).unwrap();
    assert!(
        v.get("op").is_none(),
        "数据连接首条消息不能含 op（spec §3）"
    );
    assert_eq!(v["mode"], "desktop_stream");
}

#[test]
fn input_events_parse_like_python() {
    let p = |j: &str| serde_json::from_str::<InputEvent>(j).unwrap();
    assert_eq!(
        p(r#"{"op":"mm","x":400,"y":300}"#),
        InputEvent::Mm { x: 400, y: 300 }
    );
    assert_eq!(p(r#"{"op":"md"}"#), InputEvent::Md { btn: 1 });
    assert_eq!(p(r#"{"op":"clipsync"}"#), InputEvent::Clipsync { on: true });
    assert_eq!(p(r#"{"op":"__mm_flush"}"#), InputEvent::Unknown);
    assert_eq!(p(r#"{"op":"bye"}"#), InputEvent::Bye);
}

#[test]
fn stream_notices_parse_and_tolerate_unknown() {
    let p = |j: &str| serde_json::from_str::<StreamNotice>(j).unwrap();
    assert_eq!(
        p(r#"{"op":"cursor","shape":"ibeam"}"#),
        StreamNotice::Cursor {
            shape: "ibeam".into()
        }
    );
    assert_eq!(p(r#"{"op":"resumed"}"#), StreamNotice::Resumed);
    assert_eq!(p(r#"{"op":"future_thing","x":1}"#), StreamNotice::Unknown);
}

#[test]
fn relay_hello_serializes_role_lowercase() {
    let h = relay::Hello {
        role: relay::Role::Ping,
        id: "A1B2C3".into(),
        session: String::new(),
        auth: String::new(),
    };
    let v = serde_json::to_value(&h).unwrap();
    assert_eq!(v["role"], "ping");
}

#[test]
#[ignore = "WP1 未实现"]
fn quality_lenient() {
    assert_eq!(Quality::parse_lenient(Some("eco")), Quality::Eco);
    assert_eq!(Quality::parse_lenient(Some("ultra")), Quality::Auto);
    assert_eq!(Quality::parse_lenient(None), Quality::Auto);
}

#[test]
#[ignore = "WP1 未实现"]
fn packet_roundtrip_empty_and_limits() {
    let mut buf = Vec::new();
    wire::write_packet(&mut buf, b"").unwrap();
    assert_eq!(buf, [0, 0, 0, 0]);
    assert!(
        wire::read_json(&mut Cursor::new(&buf)).unwrap().is_empty(),
        "空负载应解成 {{}}"
    );
    // 超过上限
    let big = (wire::MSG_MAX + 1).to_be_bytes();
    assert!(matches!(
        wire::read_packet(&mut Cursor::new(big), wire::MSG_MAX),
        Err(ProtoError::TooLarge { .. })
    ));
    // 读到一半断开
    let cut = [0u8, 0, 0, 5, b'{'];
    assert!(matches!(
        wire::read_packet(&mut Cursor::new(cut), wire::MSG_MAX),
        Err(ProtoError::Closed)
    ));
}

#[test]
#[ignore = "WP1 未实现"]
fn json_keeps_utf8_unescaped() {
    let mut buf = Vec::new();
    wire::write_json(&mut buf, &serde_json::json!({"text": "强密码"})).unwrap();
    assert!(
        std::str::from_utf8(&buf[4..]).unwrap().contains("强密码"),
        "中文不应被转义（与 Python ensure_ascii=False 一致）"
    );
    let back = wire::read_json(&mut Cursor::new(&buf)).unwrap();
    assert_eq!(back["text"], "强密码");
}

#[test]
#[ignore = "WP1 未实现"]
fn batch_entries_roundtrip_and_rel_rules() {
    let mut buf = Vec::new();
    batch::write_entry_header(&mut buf, "a/中.txt", 3).unwrap();
    batch::write_eof(&mut buf).unwrap();
    let mut cur = Cursor::new(&buf);
    assert_eq!(
        batch::read_entry_header(&mut cur).unwrap(),
        Some(("a/中.txt".into(), 3))
    );
    assert_eq!(batch::read_entry_header(&mut cur).unwrap(), None);
    assert_eq!(batch::validate_rel(r"\a\b/").unwrap(), ["a", "b"]);
    for bad in ["", "a/../b", "a//b", "C:/x", ".."] {
        assert!(batch::validate_rel(bad).is_err(), "{bad:?} 应被拒绝");
    }
}

#[test]
#[ignore = "WP1 未实现"]
fn relay_line_reads_byte_by_byte() {
    // 换行之后是 TLS 流，read_line 不能多读
    let data = b"{\"ok\":true}\n\x16\x03\x01";
    let mut cur = Cursor::new(&data[..]);
    assert_eq!(relay::read_line(&mut cur).unwrap(), "{\"ok\":true}");
    assert_eq!(cur.position(), 12);
}

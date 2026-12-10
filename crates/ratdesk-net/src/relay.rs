//! 中继：服务器端（部署在公网 VPS）与被控端注册循环（spec §7；py:1534–1758）。
//! 中继只转发字节，看不到 TLS 内容。

use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::net::{Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread;
use std::time::{Duration, Instant};

use ratdesk_core::server::{ServerCtx, handle_connection};
use ratdesk_proto::auth;
use ratdesk_proto::relay::{Hello, Reply, Role, read_line, write_line};

use crate::dial::{DIAL_TIMEOUT, connect_bounded, parse_relay};
use crate::tls::{accept_tls, tune};

/// 中继里暂存的 client 连接，等 target 来 dial。
struct Session {
    client: TcpStream,
    deadline: Instant,
}

/// 在线目标机注册表：每个目标机句柄带独立互斥锁，避免多流并发写 `dial` 通知交错或无锁竞争。
type TargetMap = Arc<Mutex<HashMap<String, Arc<Mutex<TcpStream>>>>>;

/// 运行中继服务器。`password` 为 `None` 时任何人都能用——调用方必须显式确认（`--insecure-relay`）。
/// client 暂存 15 s 等 target 来 dial；桥接后双向泵字节，任一侧断开就两侧都关。
pub fn relay_server(bind: SocketAddr, password: Option<String>) -> io::Result<()> {
    let listener = TcpListener::bind(bind)
        .map_err(|e| io::Error::new(e.kind(), format!("中继端口 {} 无法监听（{e}）", bind)))?;
    let targets: TargetMap = Arc::new(Mutex::new(HashMap::new()));
    let sessions: Arc<Mutex<HashMap<String, Session>>> = Arc::new(Mutex::new(HashMap::new()));

    {
        let sessions = sessions.clone();
        thread::spawn(move || reap_sessions(sessions));
    }

    for incoming in listener.incoming() {
        let sock = match incoming {
            Ok(sock) => sock,
            Err(e) => {
                eprintln!("中继接受连接失败: {e}");
                continue;
            }
        };
        let targets = targets.clone();
        let sessions = sessions.clone();
        let password = password.clone();
        thread::spawn(move || {
            if let Err(e) = handle_relay(sock, targets, sessions, password) {
                eprintln!("中继连接异常: {e}");
            }
        });
    }
    Ok(())
}

fn handle_relay(
    mut sock: TcpStream,
    targets: TargetMap,
    sessions: Arc<Mutex<HashMap<String, Session>>>,
    password: Option<String>,
) -> io::Result<()> {
    let _ = tune(&sock);
    sock.set_read_timeout(Some(Duration::from_secs(90)))?;
    sock.set_write_timeout(Some(Duration::from_secs(90)))?;
    let line = read_line(&mut sock).map_err(io::Error::other)?;
    let hello: Hello =
        serde_json::from_str(&line).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    let role = match hello.role {
        Role::Target => "target",
        Role::Client => "client",
        Role::Dial => "dial",
        Role::Ping => "ping",
    };
    if !auth_ok(
        password.as_deref(),
        role,
        &hello.session,
        &hello.id,
        &hello.auth,
    ) {
        // 同参考实现：只记角色，不记 auth 值和会话内容（py:1657）。公网中继上的密码爆破靠这行日志才能察觉。
        eprintln!("中继: 认证失败 ({role})");
        reject(&mut sock, "relay auth failed");
        return Ok(());
    }

    match hello.role {
        Role::Target => target_register(sock, hello, targets),
        Role::Client => client_register(sock, hello, targets, sessions),
        Role::Dial => dial_bridge(sock, hello, sessions),
        Role::Ping => {
            let online = lock(&targets).contains_key(&hello.id);
            let reply = Reply {
                ok: Some(true),
                online: Some(online),
                ..Reply::default()
            };
            let _ = write_line(&mut sock, &reply);
            let _ = sock.shutdown(Shutdown::Both);
            Ok(())
        }
    }
}

fn target_register(mut sock: TcpStream, hello: Hello, targets: TargetMap) -> io::Result<()> {
    if hello.id.is_empty() {
        reject(&mut sock, "missing id");
        return Ok(());
    }
    let ident = hello.id.clone();
    let writer = Arc::new(Mutex::new(sock.try_clone()?));
    {
        let mut targets = lock(&targets);
        if targets.contains_key(&ident) {
            drop(targets);
            reject(&mut sock, "id already online");
            return Ok(());
        }
        targets.insert(ident.clone(), Arc::clone(&writer));
    }
    sock.set_read_timeout(None)?;
    sock.set_write_timeout(None)?;
    let mut buf = [0u8; 1024];
    loop {
        match sock.read(&mut buf) {
            Ok(0) => break,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => break,
            Ok(_) => {}
        }
    }
    let mut targets = lock(&targets);
    if targets
        .get(&ident)
        .is_some_and(|current| Arc::ptr_eq(current, &writer))
    {
        targets.remove(&ident);
    }
    Ok(())
}

fn client_register(
    mut sock: TcpStream,
    hello: Hello,
    targets: TargetMap,
    sessions: Arc<Mutex<HashMap<String, Session>>>,
) -> io::Result<()> {
    if hello.session.is_empty() {
        reject(&mut sock, "missing session");
        return Ok(());
    }
    let Some(target) = lock(&targets).get(&hello.id).cloned() else {
        reject(&mut sock, "target offline");
        return Ok(());
    };
    let reply = Reply {
        ok: Some(true),
        ..Reply::default()
    };
    write_line(&mut sock, &reply).map_err(io::Error::other)?;
    sock.set_read_timeout(None)?;
    sock.set_write_timeout(None)?;
    lock(&sessions).insert(
        hello.session.clone(),
        Session {
            client: sock,
            deadline: Instant::now() + Duration::from_secs(15),
        },
    );
    let dial = Reply {
        op: Some("dial".into()),
        session: Some(hello.session.clone()),
        ..Reply::default()
    };
    let notify = {
        let mut target = lock(&target);
        let _ = target.set_write_timeout(Some(DIAL_TIMEOUT));
        let res = write_line(&mut *target, &dial);
        let _ = target.set_write_timeout(None);
        if res.is_err() {
            // 通知写失败或超时说明目标长连接已失效：主动 shutdown 唤醒 target_register 退出。
            let _ = target.shutdown(Shutdown::Both);
        }
        res
    };
    if notify.is_err() {
        lock(&sessions).remove(&hello.session);
        let mut map = lock(&targets);
        if map
            .get(&hello.id)
            .is_some_and(|current| Arc::ptr_eq(current, &target))
        {
            map.remove(&hello.id);
        }
    }
    Ok(())
}

fn dial_bridge(
    sock: TcpStream,
    hello: Hello,
    sessions: Arc<Mutex<HashMap<String, Session>>>,
) -> io::Result<()> {
    let Some(session) = lock(&sessions).remove(&hello.session) else {
        let _ = sock.shutdown(Shutdown::Both);
        return Ok(());
    };
    bridge(sock, session.client);
    Ok(())
}

fn bridge(a: TcpStream, b: TcpStream) {
    let _ = a.set_read_timeout(None);
    let _ = a.set_write_timeout(None);
    let _ = b.set_read_timeout(None);
    let _ = b.set_write_timeout(None);
    let Ok(b_for_a) = b.try_clone() else {
        return;
    };
    let Ok(a_for_b) = a.try_clone() else {
        return;
    };
    let t1 = thread::spawn(move || pump(a, b_for_a));
    let t2 = thread::spawn(move || pump(b, a_for_b));
    let _ = t1.join();
    let _ = t2.join();
}

fn pump(mut from: TcpStream, mut to: TcpStream) {
    let mut buf = [0u8; 64 * 1024];
    loop {
        match from.read(&mut buf) {
            Ok(0) => break,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => break,
            Ok(n) => {
                if to.write_all(&buf[..n]).is_err() {
                    break;
                }
            }
        }
    }
    let _ = from.shutdown(Shutdown::Both);
    let _ = to.shutdown(Shutdown::Both);
}

fn reap_sessions(sessions: Arc<Mutex<HashMap<String, Session>>>) {
    loop {
        thread::sleep(Duration::from_secs(5));
        let now = Instant::now();
        let mut sessions = lock(&sessions);
        let expired: Vec<String> = sessions
            .iter()
            .filter(|(_, session)| session.deadline < now)
            .map(|(key, _)| key.clone())
            .collect();
        for key in expired {
            if let Some(session) = sessions.remove(&key) {
                let _ = session.client.shutdown(Shutdown::Both);
            }
        }
    }
}

fn auth_ok(password: Option<&str>, role: &str, session: &str, id: &str, got: &str) -> bool {
    match password {
        None | Some("") => true,
        Some(password) => {
            let want = auth::relay_auth(Some(password), role, session, id);
            auth::proof_eq(&want, got)
        }
    }
}

fn reject(sock: &mut TcpStream, why: &str) {
    let reply = Reply {
        ok: Some(false),
        error: Some(why.to_owned()),
        ..Reply::default()
    };
    let _ = write_line(sock, &reply);
    let _ = sock.shutdown(Shutdown::Both);
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// 被控端向中继注册并等 dial 通知；每个 dial 起一个线程，以 TLS 服务端身份握手后
/// 交给 `handle_connection`，peer 记作 `"relay"`。断线 10 s 后重连，永不返回。
pub fn target_loop(
    ctx: Arc<ServerCtx>,
    relay_addr: String,
    ident: String,
    tls: Arc<rustls::ServerConfig>,
) {
    let Some((host, port, password)) = parse_relay(&relay_addr) else {
        // 原始串里可能带着中继密码，不能打进日志。
        eprintln!("中继地址格式错误：应为 host[:port[:密码]]，密码里不能有冒号");
        return;
    };
    loop {
        if let Err(e) = register_once(&ctx, &host, port, password.as_deref(), &ident, &tls) {
            eprintln!("中继注册失败({e})，10 秒后重试");
        }
        thread::sleep(Duration::from_secs(10));
    }
}

fn register_once(
    ctx: &Arc<ServerCtx>,
    host: &str,
    port: u16,
    password: Option<&str>,
    ident: &str,
    tls: &Arc<rustls::ServerConfig>,
) -> io::Result<()> {
    let mut sock = connect_bounded(host, port, DIAL_TIMEOUT)?;
    tune(&sock)?;
    // 写注册 hello 也受 15 s 期限保护（connect_bounded 只设建连超时，不设读写超时）。
    sock.set_read_timeout(Some(DIAL_TIMEOUT))?;
    sock.set_write_timeout(Some(DIAL_TIMEOUT))?;
    let hello = Hello {
        role: Role::Target,
        id: ident.to_owned(),
        session: String::new(),
        auth: auth::relay_auth(password, "target", "", ident),
    };
    // 注册连接要一直等 dial 通知，写完 hello 之后不再设读写上限（同参考实现）。
    write_line(&mut sock, &hello).map_err(io::Error::other)?;
    sock.set_read_timeout(None)?;
    sock.set_write_timeout(None)?;
    loop {
        let line = read_line(&mut sock).map_err(io::Error::other)?;
        let Ok(reply) = serde_json::from_str::<Reply>(&line) else {
            continue;
        };
        if reply.ok == Some(false) {
            let reason = reply.error.unwrap_or_else(|| "未知错误".to_owned());
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                format!("中继拒绝注册: {reason}"),
            ));
        }
        if reply.op.as_deref() == Some("dial") {
            let Some(session) = reply.session else {
                continue;
            };
            let ctx = ctx.clone();
            let host = host.to_owned();
            let password = password.map(str::to_owned);
            let tls = tls.clone();
            thread::spawn(move || {
                if let Err(e) = dial_back(&ctx, &host, port, password.as_deref(), &session, &tls) {
                    eprintln!("中继拨入失败: {e}");
                }
            });
        }
    }
}

fn dial_back(
    ctx: &Arc<ServerCtx>,
    host: &str,
    port: u16,
    password: Option<&str>,
    session: &str,
    tls: &Arc<rustls::ServerConfig>,
) -> io::Result<()> {
    let mut sock = connect_bounded(host, port, DIAL_TIMEOUT)?;
    tune(&sock)?;
    // 参考实现对回拨有 15 s 上限（py:1832）：中继或对端连上之后不回数据，线程和套接字不能一直占着。
    sock.set_read_timeout(Some(DIAL_TIMEOUT))?;
    sock.set_write_timeout(Some(DIAL_TIMEOUT))?;
    let hello = Hello {
        role: Role::Dial,
        id: String::new(),
        session: session.to_owned(),
        auth: auth::relay_auth(password, "dial", session, ""),
    };
    write_line(&mut sock, &hello).map_err(io::Error::other)?;
    let mut conn = accept_tls(sock, tls, DIAL_TIMEOUT)?;
    handle_connection(ctx, &mut conn, "relay");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::{Path, PathBuf};
    use std::sync::mpsc;

    use ratdesk_core::clock::SystemClock;
    use ratdesk_core::desktop::DesktopRegistry;
    use ratdesk_core::fs::{Fs, Meta, ReadSeek, WriteSeek};
    use ratdesk_core::lockout::Lockout;
    use ratdesk_core::platform::{ExecOutput, PResult, Platform, PlatformError, System};
    use ratdesk_core::server::ServerConfig;
    use ratdesk_core::tokens::Tokens;

    struct DummyFs;
    impl Fs for DummyFs {
        fn metadata(&self, _p: &Path) -> io::Result<Meta> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn symlink_metadata(&self, _p: &Path) -> io::Result<Meta> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn read_dir(&self, _p: &Path) -> io::Result<Vec<(String, Meta)>> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn create_dir_all(&self, _p: &Path) -> io::Result<()> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn remove_all(&self, _p: &Path) -> io::Result<()> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn canonicalize(&self, _p: &Path) -> io::Result<PathBuf> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn read_link(&self, _p: &Path) -> io::Result<PathBuf> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn open_read(&self, _p: &Path) -> io::Result<Box<dyn ReadSeek>> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn open_rw(&self, _p: &Path) -> io::Result<Box<dyn WriteSeek>> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn create_truncate(&self, _p: &Path) -> io::Result<Box<dyn WriteSeek>> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn read_to_string(&self, _p: &Path) -> io::Result<String> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
        fn write_string(&self, _p: &Path, _s: &str) -> io::Result<()> {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
    }

    struct DummySystem;
    impl System for DummySystem {
        fn exec(&self, _cmd: &str, _cwd: &Path, _timeout: Duration) -> PResult<ExecOutput> {
            Err(PlatformError::Unsupported("unused".into()))
        }
        fn decode_output(&self, bytes: &[u8]) -> String {
            String::from_utf8_lossy(bytes).into_owned()
        }
        fn screenshot_png(&self) -> PResult<Vec<u8>> {
            Err(PlatformError::Unsupported("unused".into()))
        }
        fn msgbox(&self, _text: &str) -> PResult<()> {
            Err(PlatformError::Unsupported("unused".into()))
        }
        fn info(&self) -> serde_json::Map<String, serde_json::Value> {
            serde_json::Map::new()
        }
    }

    fn dummy_ctx_and_tls() -> (Arc<ServerCtx>, Arc<rustls::ServerConfig>) {
        let generated = rcgen::generate_simple_self_signed(vec!["ratdesk".to_owned()]).unwrap();
        let cert_der = generated.cert.der().to_vec();
        let bundle = crate::cert::CertBundle {
            fingerprint: auth::fingerprint(&cert_der),
            cert_der,
            key_der: generated.signing_key.serialize_der(),
            key_kind: crate::cert::KeyKind::Pkcs8,
        };
        let tls = crate::tls::server_config(&bundle).unwrap();
        let ctx = Arc::new(ServerCtx {
            config: ServerConfig {
                password: "pw".into(),
                root: None,
                no_exec: false,
                read_only: false,
                app_version: "test".into(),
            },
            fs: Arc::new(DummyFs),
            platform: Arc::new(Platform {
                name: "cli",
                capturer: None,
                injector: None,
                clipboard: None,
                system: Box::new(DummySystem),
            }),
            clock: Arc::new(SystemClock::default()),
            tokens: Tokens::default(),
            lockout: Lockout::default(),
            desktop: DesktopRegistry::default(),
            process_cwd: PathBuf::from("."),
        });
        (ctx, tls)
    }

    #[test]
    fn register_once_surfaces_relay_rejection_reason() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let (srv_done_tx, srv_done_rx) = mpsc::channel();
        let server = thread::spawn(move || {
            let (mut sock, _) = listener.accept().unwrap();
            let _ = sock.set_read_timeout(Some(Duration::from_secs(5)));
            let _ = read_line(&mut sock);
            reject(&mut sock, "relay auth failed");
            let _ = srv_done_tx.send(());
        });

        let (ctx, tls) = dummy_ctx_and_tls();
        let (cli_done_tx, cli_done_rx) = mpsc::channel();
        let client = thread::spawn(move || {
            let res = register_once(&ctx, "127.0.0.1", port, Some("wrong"), "AB12CD", &tls);
            let _ = cli_done_tx.send(res);
        });

        let err = cli_done_rx
            .recv_timeout(Duration::from_secs(5))
            .expect("register_once 应在截止时间内返回")
            .unwrap_err();
        srv_done_rx
            .recv_timeout(Duration::from_secs(5))
            .expect("测试中继应在截止时间内退出");
        client.join().unwrap();
        server.join().unwrap();

        assert_eq!(err.kind(), io::ErrorKind::PermissionDenied, "{err}");
        assert!(
            err.to_string().contains("relay auth failed"),
            "错误里应带中继返回的拒绝原因，实际: {err}"
        );
    }

    #[test]
    fn concurrent_client_registers_serialize_dial_lines() {
        let target_listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let target_addr = target_listener.local_addr().unwrap();
        let mut target_rx = TcpStream::connect(target_addr).unwrap();
        let (target_tx, _) = target_listener.accept().unwrap();
        target_rx
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();

        let targets: TargetMap = Arc::new(Mutex::new(HashMap::new()));
        lock(&targets).insert("AB12CD".to_owned(), Arc::new(Mutex::new(target_tx)));
        let sessions: Arc<Mutex<HashMap<String, Session>>> = Arc::new(Mutex::new(HashMap::new()));

        const N: usize = 8;
        let mut handles = Vec::with_capacity(N);
        let mut client_peers = Vec::with_capacity(N);
        for idx in 0..N {
            let lsn = TcpListener::bind("127.0.0.1:0").unwrap();
            let addr = lsn.local_addr().unwrap();
            let peer = TcpStream::connect(addr).unwrap();
            peer.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
            let (sock, _) = lsn.accept().unwrap();
            client_peers.push(peer);

            let targets = Arc::clone(&targets);
            let sessions = Arc::clone(&sessions);
            let hello = Hello {
                role: Role::Client,
                id: "AB12CD".to_owned(),
                session: format!("sess-{idx:02}"),
                auth: String::new(),
            };
            let (done_tx, done_rx) = mpsc::channel();
            let handle = thread::spawn(move || {
                let res = client_register(sock, hello, targets, sessions);
                let _ = done_tx.send(res);
            });
            handles.push((done_rx, handle));
        }

        let mut received = std::collections::BTreeSet::new();
        for _ in 0..N {
            let line = read_line(&mut target_rx).expect("目标机应收到完整的 dial 行");
            let reply: Reply = serde_json::from_str(&line).expect("并发写出的 JSON 行不应交错损坏");
            assert_eq!(reply.op.as_deref(), Some("dial"));
            received.insert(reply.session.expect("应携带 session"));
        }
        for (done_rx, handle) in handles {
            done_rx
                .recv_timeout(Duration::from_secs(5))
                .expect("client_register 应在截止时间内返回")
                .unwrap();
            handle.join().unwrap();
        }
        for mut peer in client_peers {
            let line = read_line(&mut peer).expect("客户端应收到 ok:true 回应");
            let reply: Reply = serde_json::from_str(&line).unwrap();
            assert_eq!(reply.ok, Some(true));
        }
        let expected: std::collections::BTreeSet<String> =
            (0..N).map(|idx| format!("sess-{idx:02}")).collect();
        assert_eq!(received, expected);
    }

    #[test]
    fn client_register_rejects_empty_session() {
        let targets: TargetMap = Arc::new(Mutex::new(HashMap::new()));
        let sessions: Arc<Mutex<HashMap<String, Session>>> = Arc::new(Mutex::new(HashMap::new()));
        let lsn = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = lsn.local_addr().unwrap();
        let mut peer = TcpStream::connect(addr).unwrap();
        peer.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let (sock, _) = lsn.accept().unwrap();

        let hello = Hello {
            role: Role::Client,
            id: "AB12CD".to_owned(),
            session: String::new(),
            auth: String::new(),
        };
        client_register(sock, hello, Arc::clone(&targets), Arc::clone(&sessions)).unwrap();
        let line = read_line(&mut peer).unwrap();
        let reply: Reply = serde_json::from_str(&line).unwrap();
        assert_eq!(reply.ok, Some(false));
        assert_eq!(reply.error.as_deref(), Some("missing session"));
        assert!(lock(&sessions).is_empty());
    }

    #[test]
    fn client_register_evicts_dead_target_on_notify_failure() {
        let target_lsn = TcpListener::bind("127.0.0.1:0").unwrap();
        let target_addr = target_lsn.local_addr().unwrap();
        let target_peer = TcpStream::connect(target_addr).unwrap();
        let (target_tx, _) = target_lsn.accept().unwrap();
        // 关闭本地写端并丢弃对端，制造必定失败的写目标连接。
        let _ = target_tx.shutdown(Shutdown::Both);
        drop(target_peer);

        let targets: TargetMap = Arc::new(Mutex::new(HashMap::new()));
        lock(&targets).insert("AB12CD".to_owned(), Arc::new(Mutex::new(target_tx)));
        let sessions: Arc<Mutex<HashMap<String, Session>>> = Arc::new(Mutex::new(HashMap::new()));

        let client_lsn = TcpListener::bind("127.0.0.1:0").unwrap();
        let client_addr = client_lsn.local_addr().unwrap();
        let _client_peer = TcpStream::connect(client_addr).unwrap();
        let (client_sock, _) = client_lsn.accept().unwrap();

        let hello = Hello {
            role: Role::Client,
            id: "AB12CD".to_owned(),
            session: "dead-sess".to_owned(),
            auth: String::new(),
        };
        client_register(
            client_sock,
            hello,
            Arc::clone(&targets),
            Arc::clone(&sessions),
        )
        .unwrap();
        assert!(
            !lock(&sessions).contains_key("dead-sess"),
            "通知目标失败后应立即清理 session"
        );
        assert!(
            !lock(&targets).contains_key("AB12CD"),
            "通知目标失败后应立即移出失联 target，避免阻塞重连"
        );
    }
}

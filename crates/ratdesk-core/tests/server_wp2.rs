//! WP2 契约：用内存 Conn / Fs 跑认证、控制操作、数据连接、门控与 root 越界。
#![allow(clippy::unwrap_used)]

use std::collections::{HashMap, VecDeque};
use std::io::{self, Cursor, Read, Seek, SeekFrom, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::thread;
use std::time::Duration;

use ratdesk_core::clock::Clock;
use ratdesk_core::desktop::DesktopRegistry;
use ratdesk_core::fs::{Fs, Meta, ReadSeek, WriteSeek};
use ratdesk_core::lockout::Lockout;
use ratdesk_core::platform::{ExecOutput, PResult, Platform, PlatformError, System};
use ratdesk_core::server::{Conn, ServerConfig, ServerCtx, handle_connection};
use ratdesk_core::tokens::Tokens;
use ratdesk_proto::{auth, hex, wire};
use serde_json::{Map, Value, json};

fn base() -> PathBuf {
    if cfg!(windows) {
        PathBuf::from(r"C:\work")
    } else {
        PathBuf::from("/work")
    }
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

struct FakeClock(Mutex<Duration>);

impl Default for FakeClock {
    fn default() -> Self {
        Self(Mutex::new(Duration::ZERO))
    }
}

impl Clock for FakeClock {
    fn now(&self) -> Duration {
        *lock(&self.0)
    }
}

struct TestSystem;

impl System for TestSystem {
    fn exec(&self, _cmd: &str, _cwd: &Path, _timeout: Duration) -> PResult<ExecOutput> {
        Ok(ExecOutput {
            code: 0,
            elapsed: Duration::ZERO,
            stdout: b"ok".to_vec(),
            stderr: Vec::new(),
        })
    }

    fn decode_output(&self, bytes: &[u8]) -> String {
        String::from_utf8_lossy(bytes).into_owned()
    }

    fn screenshot_png(&self) -> PResult<Vec<u8>> {
        Err(PlatformError::Unsupported("无截图".into()))
    }

    fn msgbox(&self, _text: &str) -> PResult<()> {
        Ok(())
    }

    fn info(&self) -> Map<String, Value> {
        Map::new()
    }
}

struct MemFs {
    state: Arc<Mutex<MemState>>,
}

#[derive(Default)]
struct MemState {
    entries: HashMap<PathBuf, MemEntry>,
    links: HashMap<PathBuf, PathBuf>,
}

#[derive(Clone)]
struct MemEntry {
    dir: bool,
    data: Vec<u8>,
    mtime: i64,
}

impl MemFs {
    fn new() -> Self {
        Self {
            state: Arc::new(Mutex::new(MemState::default())),
        }
    }

    fn dir(&self, path: impl AsRef<Path>) {
        let path = path.as_ref().to_path_buf();
        for ancestor in path.ancestors() {
            lock(&self.state).entries.insert(
                ancestor.to_path_buf(),
                MemEntry {
                    dir: true,
                    data: Vec::new(),
                    mtime: 0,
                },
            );
        }
    }

    fn file(&self, path: impl AsRef<Path>, data: impl Into<Vec<u8>>) {
        lock(&self.state).entries.insert(
            path.as_ref().to_path_buf(),
            MemEntry {
                dir: false,
                data: data.into(),
                mtime: 0,
            },
        );
    }

    fn link(&self, path: impl AsRef<Path>, target: impl AsRef<Path>) {
        lock(&self.state)
            .links
            .insert(path.as_ref().to_path_buf(), target.as_ref().to_path_buf());
    }
}

impl Fs for MemFs {
    fn metadata(&self, p: &Path) -> io::Result<Meta> {
        let state = lock(&self.state);
        if let Some(entry) = state.entries.get(p) {
            return Ok(Meta {
                is_dir: entry.dir,
                len: if entry.dir {
                    0
                } else {
                    entry.data.len() as u64
                },
                mtime: entry.mtime,
            });
        }
        if state.links.contains_key(p) {
            return Ok(Meta {
                is_dir: false,
                len: 0,
                mtime: 0,
            });
        }
        Err(io::Error::new(io::ErrorKind::NotFound, "不存在"))
    }

    fn read_dir(&self, p: &Path) -> io::Result<Vec<(String, Meta)>> {
        let state = lock(&self.state);
        let mut out = Vec::new();
        for (path, entry) in &state.entries {
            if path.parent() != Some(p) || path == p {
                continue;
            }
            let name = path
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_default();
            out.push((
                name,
                Meta {
                    is_dir: entry.dir,
                    len: if entry.dir {
                        0
                    } else {
                        entry.data.len() as u64
                    },
                    mtime: entry.mtime,
                },
            ));
        }
        Ok(out)
    }

    fn create_dir_all(&self, p: &Path) -> io::Result<()> {
        for ancestor in p.ancestors() {
            lock(&self.state).entries.insert(
                ancestor.to_path_buf(),
                MemEntry {
                    dir: true,
                    data: Vec::new(),
                    mtime: 0,
                },
            );
        }
        Ok(())
    }

    fn remove_all(&self, p: &Path) -> io::Result<()> {
        let mut state = lock(&self.state);
        let existed = state.entries.remove(p).is_some();
        state.links.remove(p);
        let prefix = p.to_path_buf();
        state.entries.retain(|path, _| !path.starts_with(&prefix));
        if existed {
            Ok(())
        } else {
            Err(io::Error::new(io::ErrorKind::NotFound, "不存在"))
        }
    }

    fn canonicalize(&self, p: &Path) -> io::Result<PathBuf> {
        let state = lock(&self.state);
        let mut current = lexical(p);
        for _ in 0..32 {
            let Some(target) = state.links.get(&current).cloned() else {
                break;
            };
            current = lexical(&target);
        }
        Ok(current)
    }

    fn open_read(&self, p: &Path) -> io::Result<Box<dyn ReadSeek>> {
        let state = lock(&self.state);
        let entry = state
            .entries
            .get(p)
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "不存在"))?;
        Ok(Box::new(Cursor::new(entry.data.clone())))
    }

    fn open_rw(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>> {
        if !lock(&self.state).entries.contains_key(p) {
            return Err(io::Error::new(io::ErrorKind::NotFound, "不存在"));
        }
        Ok(Box::new(MemFile {
            state: self.state.clone(),
            path: p.to_path_buf(),
            pos: 0,
        }))
    }

    fn create_truncate(&self, p: &Path) -> io::Result<Box<dyn WriteSeek>> {
        lock(&self.state).entries.insert(
            p.to_path_buf(),
            MemEntry {
                dir: false,
                data: Vec::new(),
                mtime: 0,
            },
        );
        Ok(Box::new(MemFile {
            state: self.state.clone(),
            path: p.to_path_buf(),
            pos: 0,
        }))
    }

    fn read_to_string(&self, p: &Path) -> io::Result<String> {
        let state = lock(&self.state);
        let entry = state
            .entries
            .get(p)
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "不存在"))?;
        String::from_utf8(entry.data.clone())
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "不是 UTF-8"))
    }

    fn write_string(&self, p: &Path, s: &str) -> io::Result<()> {
        lock(&self.state).entries.insert(
            p.to_path_buf(),
            MemEntry {
                dir: false,
                data: s.as_bytes().to_vec(),
                mtime: 0,
            },
        );
        Ok(())
    }
}

struct MemFile {
    state: Arc<Mutex<MemState>>,
    path: PathBuf,
    pos: u64,
}

impl Read for MemFile {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let state = lock(&self.state);
        let entry = state
            .entries
            .get(&self.path)
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "不存在"))?;
        let start = self.pos as usize;
        if start >= entry.data.len() {
            return Ok(0);
        }
        let n = buf.len().min(entry.data.len() - start);
        buf[..n].copy_from_slice(&entry.data[start..start + n]);
        self.pos += n as u64;
        Ok(n)
    }
}

impl Write for MemFile {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let mut state = lock(&self.state);
        let entry = state
            .entries
            .get_mut(&self.path)
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "不存在"))?;
        let start = self.pos as usize;
        let end = start + buf.len();
        if entry.data.len() < end {
            entry.data.resize(end, 0);
        }
        entry.data[start..end].copy_from_slice(buf);
        self.pos += buf.len() as u64;
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Seek for MemFile {
    fn seek(&mut self, pos: SeekFrom) -> io::Result<u64> {
        let state = lock(&self.state);
        let entry = state
            .entries
            .get(&self.path)
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "不存在"))?;
        let new = match pos {
            SeekFrom::Start(value) => value,
            SeekFrom::Current(delta) => self.pos.saturating_add_signed(delta),
            SeekFrom::End(delta) => (entry.data.len() as i64).saturating_add(delta).max(0) as u64,
        };
        self.pos = new;
        Ok(new)
    }
}

fn lexical(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Prefix(prefix) => out.push(prefix.as_os_str()),
            Component::RootDir => out.push(component.as_os_str()),
            Component::CurDir => {}
            Component::ParentDir => {
                out.pop();
            }
            Component::Normal(name) => out.push(name),
        }
    }
    out
}

struct Pipe {
    buf: VecDeque<u8>,
    closed: bool,
}

struct Duplex {
    reader: Arc<(Mutex<Pipe>, Condvar)>,
    writer: Arc<(Mutex<Pipe>, Condvar)>,
}

fn duplex() -> (Duplex, Duplex) {
    let a = Arc::new((
        Mutex::new(Pipe {
            buf: VecDeque::new(),
            closed: false,
        }),
        Condvar::new(),
    ));
    let b = Arc::new((
        Mutex::new(Pipe {
            buf: VecDeque::new(),
            closed: false,
        }),
        Condvar::new(),
    ));
    (
        Duplex {
            reader: a.clone(),
            writer: b.clone(),
        },
        Duplex {
            reader: b,
            writer: a,
        },
    )
}

impl Read for Duplex {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            let (mutex, condvar) = &*self.reader;
            let mut pipe = lock(mutex);
            if let Some(byte) = pipe.buf.pop_front() {
                buf[0] = byte;
                return Ok(1);
            }
            if pipe.closed {
                return Ok(0);
            }
            pipe = condvar
                .wait(pipe)
                .unwrap_or_else(|poisoned| poisoned.into_inner());
        }
    }
}

impl Write for Duplex {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let (mutex, condvar) = &*self.writer;
        lock(mutex).buf.extend(buf.iter().copied());
        condvar.notify_all();
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Drop for Duplex {
    fn drop(&mut self) {
        let (mutex, condvar) = &*self.writer;
        lock(mutex).closed = true;
        condvar.notify_all();
    }
}

impl Conn for Duplex {
    fn set_timeout(&mut self, _d: Option<Duration>) -> io::Result<()> {
        Ok(())
    }
}

fn make_ctx(
    fs: Arc<dyn Fs>,
    password: &str,
    root: Option<PathBuf>,
    no_exec: bool,
    read_only: bool,
) -> Arc<ServerCtx> {
    Arc::new(ServerCtx {
        config: ServerConfig {
            password: password.into(),
            root,
            no_exec,
            read_only,
            app_version: "rust-test".into(),
        },
        fs,
        platform: Arc::new(Platform {
            name: "cli",
            capturer: None,
            injector: None,
            clipboard: None,
            system: Box::new(TestSystem),
        }),
        clock: Arc::new(FakeClock::default()),
        tokens: Tokens::default(),
        lockout: Lockout::default(),
        desktop: DesktopRegistry::default(),
        process_cwd: base(),
    })
}

struct Connector {
    client: Duplex,
    thread: Option<thread::JoinHandle<()>>,
}

impl Connector {
    fn new(ctx: Arc<ServerCtx>) -> Self {
        let (client, mut server) = duplex();
        let ctx_for_thread = ctx.clone();
        let thread = thread::spawn(move || {
            handle_connection(&ctx_for_thread, &mut server, "1.2.3.4");
        });
        Self {
            client,
            thread: Some(thread),
        }
    }

    fn send(&mut self, value: &Value) {
        wire::write_json(&mut self.client, value).unwrap();
    }

    fn recv(&mut self) -> Map<String, Value> {
        wire::read_json(&mut self.client).unwrap()
    }

    fn auth(&mut self, password: &str) -> Map<String, Value> {
        let nc = [9u8; 16];
        self.send(&json!({
            "op": "auth1",
            "nc": hex::encode(&nc),
            "ver": 2,
            "app": "test",
        }));
        let hello = self.recv();
        let salt = hex::decode(hello["salt"].as_str().unwrap()).unwrap();
        let key = auth::derive_key(password, &salt);
        self.send(&json!({
            "op": "auth2",
            "proof": auth::proof_client(&key, &nc, &salt),
        }));
        self.recv()
    }

    fn call(&mut self, op: &str, args: Value) -> Map<String, Value> {
        let mut message = match args {
            Value::Object(map) => map,
            _ => Map::new(),
        };
        message.insert("op".into(), op.into());
        self.send(&Value::Object(message));
        self.recv()
    }

    fn bye(mut self) {
        self.send(&json!({"op": "bye"}));
        let _ = self.recv();
        if let Some(thread) = self.thread.take() {
            thread.join().unwrap();
        }
    }

    fn finish(mut self) {
        if let Some(thread) = self.thread.take() {
            thread.join().unwrap();
        }
    }
}

fn data_start(ctx: &Arc<ServerCtx>, hello: Value) -> (Duplex, thread::JoinHandle<()>) {
    let (client, mut server) = duplex();
    let ctx = ctx.clone();
    let thread = thread::spawn(move || {
        let hello = serde_json::from_value(hello).unwrap();
        ratdesk_core::data::handle(&ctx, &mut server, "1.2.3.4", hello);
    });
    (client, thread)
}

fn file_content(fs: &MemFs, path: &Path) -> Vec<u8> {
    lock(&fs.state).entries.get(path).unwrap().data.clone()
}

#[test]
fn auth_and_control_ops() {
    let fs = Arc::new(MemFs::new());
    let root = base().join("root");
    fs.dir(&root);
    fs.dir(root.join("sub"));
    fs.file(root.join("a.txt"), b"hello".to_vec());
    let ctx = make_ctx(fs.clone(), "pw", Some(root.clone()), false, false);

    let mut c = Connector::new(ctx);
    let hello = c.auth("pw");
    assert_eq!(hello["ok"], true);
    assert_eq!(hello["app"], "rust-test");
    assert_eq!(hello["cwd"], root.to_string_lossy().as_ref());

    let ls = c.call("ls", json!({}));
    assert_eq!(ls["ok"], true);
    let names: Vec<&str> = ls["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|entry| entry["n"].as_str().unwrap())
        .collect();
    assert!(names.contains(&"a.txt"));
    assert!(names.contains(&"sub"));

    assert_eq!(c.call("cd", json!({"path": "sub"}))["ok"], true);
    let stat = c.call("stat", json!({"path": "../a.txt"}));
    assert_eq!(stat["size"], 5);
    assert_eq!(c.call("mkdir", json!({"path": "new"}))["ok"], true);
    assert_eq!(
        c.call("mkdirs", json!({"path": ".", "dirs": ["x/y"]}))["ok"],
        true
    );
    assert_eq!(c.call("del", json!({"path": "new"}))["ok"], true);
    c.bye();
}

#[test]
fn auth_failure_and_version_mismatch() {
    let fs = Arc::new(MemFs::new());
    let ctx = make_ctx(fs, "pw", None, false, false);

    let mut c = Connector::new(ctx.clone());
    assert_eq!(c.auth("wrong")["ok"], false);
    c.finish();

    let mut c = Connector::new(ctx);
    c.send(&json!({"op": "auth1", "nc": "00", "ver": 1, "app": "old"}));
    let response = c.recv();
    assert_eq!(response["ok"], false);
    assert!(response["error"].as_str().unwrap().contains("协议版本"));
    c.finish();
}

#[test]
fn put_get_and_resume() {
    let fs = Arc::new(MemFs::new());
    let root = base().join("root");
    fs.dir(&root);
    let ctx = make_ctx(fs.clone(), "pw", Some(root.clone()), false, false);
    let mut c = Connector::new(ctx.clone());
    c.auth("pw");

    let path = "big.bin";
    let target = root.join(path);
    let content = b"0123456789";
    let put = c.call(
        "put_file",
        json!({"path": path, "size": content.len(), "nstreams": 2}),
    );
    assert_eq!(put["ok"], true);
    let token = put["token"].as_str().unwrap();
    let ranges = put["ranges"].as_array().unwrap().clone();
    let mut threads = Vec::new();
    for range in ranges {
        let offset = range[0].as_u64().unwrap();
        let len = range[1].as_u64().unwrap();
        let chunk = &content[offset as usize..(offset + len) as usize];
        let (mut client, thread) = data_start(
            &ctx,
            json!({"token": token, "offset": offset, "length": len}),
        );
        client.write_all(chunk).unwrap();
        threads.push(thread);
    }
    for thread in threads {
        thread.join().unwrap();
    }
    assert_eq!(file_content(&fs, &target), content);
    assert_eq!(
        c.call("put_end", json!({"path": path, "size": content.len()}))["ok"],
        true
    );

    let get = c.call("get_file", json!({"path": path, "nstreams": 1}));
    let token = get["token"].as_str().unwrap();
    let (mut client, thread) = data_start(
        &ctx,
        json!({"token": token, "offset": 0, "length": content.len()}),
    );
    let mut got = vec![0u8; content.len()];
    client.read_exact(&mut got).unwrap();
    thread.join().unwrap();
    assert_eq!(got, content);

    let sidecar = root.join("big.bin.lpart");
    fs.file(
        &sidecar,
        br#"{"size":10,"nstreams":2,"done":[[0,5]]}"#.to_vec(),
    );
    let resumed = c.call(
        "put_file",
        json!({"path": path, "size": content.len(), "nstreams": 2}),
    );
    assert_eq!(resumed["resume"], true);
    assert_eq!(resumed["done"], json!([[0, 5]]));
    let token = resumed["token"].as_str().unwrap();
    let (mut client, thread) = data_start(&ctx, json!({"token": token, "offset": 5, "length": 5}));
    client.write_all(b"56789").unwrap();
    thread.join().unwrap();
    assert_eq!(
        c.call("put_end", json!({"path": path, "size": content.len()}))["ok"],
        true
    );
    c.bye();
}

#[test]
fn batch_put_and_get() {
    let fs = Arc::new(MemFs::new());
    let root = base().join("root");
    fs.dir(&root);
    let ctx = make_ctx(fs.clone(), "pw", Some(root.clone()), false, false);
    let mut c = Connector::new(ctx.clone());
    c.auth("pw");

    let put = c.call("put_batch", json!({"path": "in"}));
    let token = put["token"].as_str().unwrap().to_owned();
    let (mut client, thread) = data_start(&ctx, json!({"token": token}));
    ratdesk_proto::batch::write_entry_header(&mut client, "a/b.txt", 3).unwrap();
    client.write_all(b"abc").unwrap();
    ratdesk_proto::batch::write_entry_header(&mut client, "c.txt", 2).unwrap();
    client.write_all(b"de").unwrap();
    ratdesk_proto::batch::write_eof(&mut client).unwrap();
    let response = wire::read_json(&mut client).unwrap();
    thread.join().unwrap();
    assert_eq!(response["files"], 2);
    assert_eq!(response["bytes"], 5);
    assert_eq!(
        c.call("put_batch_end", json!({"token": token}))["done"],
        json!(["a/b.txt", "c.txt"])
    );
    assert_eq!(file_content(&fs, &root.join("in/a/b.txt")), b"abc");

    let begin = c.call("get_begin", json!({"path": "in"}));
    assert_eq!(begin["kind"], "batch");
    assert!(
        begin["batch"]
            .as_array()
            .unwrap()
            .iter()
            .any(|entry| entry["rel"] == "a/b.txt")
    );
    let token = begin["token"].as_str().unwrap().to_owned();
    let (mut client, thread) = data_start(&ctx, json!({"token": token, "idx": 0, "k": 1}));
    let mut entries = Vec::new();
    while let Some((rel, size)) = ratdesk_proto::batch::read_entry_header(&mut client).unwrap() {
        let mut data = vec![0u8; size as usize];
        client.read_exact(&mut data).unwrap();
        entries.push((rel, data));
    }
    let response = wire::read_json(&mut client).unwrap();
    thread.join().unwrap();
    assert_eq!(response["ok"], true);
    assert!(entries.contains(&("c.txt".into(), b"de".to_vec())));
    c.bye();
}

#[test]
fn speed_and_gates() {
    let fs = Arc::new(MemFs::new());
    let root = base().join("root");
    fs.dir(&root);
    let ctx = make_ctx(fs.clone(), "pw", Some(root.clone()), true, true);
    let mut c = Connector::new(ctx.clone());
    c.auth("pw");

    assert_eq!(c.call("exec", json!({"cmd": "echo hi"}))["ok"], false);
    assert_eq!(c.call("mkdir", json!({"path": "x"}))["ok"], false);

    let speed = c.call("speed_begin", json!({"mb": 1, "dir": "down"}));
    let token = speed["token"].as_str().unwrap().to_owned();
    let (mut client, thread) = data_start(&ctx, json!({"token": token}));
    let mut got = vec![0u8; 1024 * 1024];
    client.read_exact(&mut got).unwrap();
    let response = wire::read_json(&mut client).unwrap();
    thread.join().unwrap();
    assert_eq!(response["ok"], true);
    assert_eq!(response["bytes"], 1024 * 1024);
    c.bye();
}

#[test]
fn root_escape_rejects_parent_and_symlink() {
    let fs = Arc::new(MemFs::new());
    let root = base().join("root");
    fs.dir(&root);
    fs.file(base().join("outside.txt"), b"secret".to_vec());
    fs.link(root.join("link"), base().join("outside.txt"));
    let ctx = make_ctx(fs, "pw", Some(root), false, false);
    let mut c = Connector::new(ctx);
    c.auth("pw");

    let parent = c.call("ls", json!({"path": "../outside.txt"}));
    assert_eq!(parent["ok"], false);
    assert!(parent["error"].as_str().unwrap().contains("权限"));

    let link = c.call("stat", json!({"path": "link"}));
    assert_eq!(link["ok"], false);
    assert!(link["error"].as_str().unwrap().contains("权限"));
    c.bye();
}

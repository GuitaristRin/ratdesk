//! `CliSystem::exec` 走真实 shell：命令原样交给 cmd / sh，在会话目录里执行，输出按系统代码页解码。
//!
//! 这些是需要真实依赖的集成测试：依赖本机的 shell，在系统临时目录下的独立目录里执行。
#![allow(clippy::unwrap_used)]

mod common;

use std::fs;
use std::path::Path;
use std::time::Duration;

use common::TempDir;
use ratdesk_core::platform::{ExecOutput, System};
use ratdesk_platform::cli::CliSystem;

/// `exec` 自带超时和杀进程；这里再给一个短上限，命令卡住时测试快速失败，而不是等默认的 1 小时。
const EXEC_TIMEOUT: Duration = Duration::from_secs(60);

fn exec(cmd: &str, cwd: &Path) -> ExecOutput {
    CliSystem
        .exec(cmd, cwd, EXEC_TIMEOUT)
        .expect("应能启动 shell")
}

/// 跑一条应当成功的命令，返回解码后的 stdout（去掉行尾换行）。
fn stdout_of(cmd: &str, cwd: &Path) -> String {
    let output = exec(cmd, cwd);
    assert_eq!(
        output.code,
        0,
        "命令 {cmd:?} 失败，stderr: {}",
        CliSystem.decode_output(&output.stderr)
    );
    CliSystem
        .decode_output(&output.stdout)
        .trim_end()
        .to_owned()
}

#[test]
fn quoted_command_reaches_the_shell_verbatim() {
    let dir = TempDir::new();
    fs::create_dir(dir.path().join("dir with space")).unwrap();
    let target = dir.path().join("dir with space").join("target file.txt");
    fs::write(&target, b"x").unwrap();

    // 带空格的路径要靠引号才说得清。控制端常把整条命令再包一层 cmd /c "…"，这同样依赖引号原样到达 cmd。
    // Command::arg 会把参数里的双引号转义成 \"，cmd 不认这套规则：两种写法都会失败。
    #[cfg(windows)]
    {
        assert_eq!(
            stdout_of(r#"echo "hello world""#, dir.path()),
            r#""hello world""#
        );
        assert_eq!(
            stdout_of(r#"dir "dir with space" /b"#, dir.path()),
            "target file.txt"
        );
        assert_eq!(stdout_of(r#"cmd /c "echo nested""#, dir.path()), "nested");
    }
    #[cfg(not(windows))]
    {
        assert_eq!(
            stdout_of(r#"echo "hello world""#, dir.path()),
            "hello world"
        );
        assert_eq!(
            stdout_of(r#"ls "dir with space""#, dir.path()),
            "target file.txt"
        );
    }
}

/// Windows：echo 会把引号原样打出来，所以逐字节断言放在这里，同时确认行尾是 cmd 的 CRLF。
#[cfg(windows)]
#[test]
fn quoted_echo_output_is_byte_exact() {
    let dir = TempDir::new();
    let output = exec(r#"echo "hello world""#, dir.path());
    assert_eq!(output.stdout, b"\"hello world\"\r\n");
    assert_eq!(output.code, 0);
}

#[cfg(windows)]
#[test]
fn gbk_output_is_decoded_through_code_page_936() {
    let dir = TempDir::new();
    // 「中文」的 GBK 字节。type 原样输出文件内容，不经过控制台编码转换，结果不依赖测试机的区域设置。
    fs::write(dir.path().join("gbk.txt"), [0xd6, 0xd0, 0xce, 0xc4]).unwrap();
    assert_eq!(stdout_of("type gbk.txt", dir.path()), "中文");
}

#[cfg(not(windows))]
#[test]
fn utf8_output_is_decoded() {
    let dir = TempDir::new();
    assert_eq!(stdout_of("printf '中文'", dir.path()), "中文");
}

#[test]
fn exec_runs_in_the_session_directory() {
    let dir = TempDir::new();
    let sub = dir.path().join("sub");
    fs::create_dir(&sub).unwrap();
    // 相对路径命令落在会话目录里：回显出来的当前目录就是它。
    #[cfg(windows)]
    let printed = stdout_of("cd", &sub);
    #[cfg(not(windows))]
    let printed = stdout_of("pwd", &sub);
    let expected = fs::canonicalize(&sub)
        .unwrap()
        .to_string_lossy()
        .into_owned();
    // canonicalize 在 Windows 上带 `\\?\` 前缀，cd 打印的是普通路径。
    let expected = expected
        .strip_prefix(r"\\?\")
        .unwrap_or(&expected)
        .to_owned();
    if cfg!(windows) {
        assert_eq!(printed.to_lowercase(), expected.to_lowercase());
    } else {
        assert_eq!(printed, expected);
    }
}

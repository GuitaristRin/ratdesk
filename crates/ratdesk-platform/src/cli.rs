//! 无图形会话时的 `System` 实现：只有 exec 和 info；截图 / 消息框返回 `Unsupported`（照实上报，不假装成功）。
//! Note: 命令串为什么必须原样交给 shell、输出怎么解码，见
//! .agents/notes/implemented/bug-fix/2026-12-04-rust-exec-shell-and-identity.md

use std::io::Read;
use std::path::Path;
use std::process::{Command, ExitStatus, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use ratdesk_core::platform::{EXEC_OUTPUT_MAX, ExecOutput, PResult, PlatformError, System};
use serde_json::{Map, Value};

/// 无桌面环境的系统能力。
#[derive(Debug, Default, Clone, Copy)]
pub struct CliSystem;

impl System for CliSystem {
    fn exec(&self, cmd: &str, cwd: &Path, timeout: Duration) -> PResult<ExecOutput> {
        let start = Instant::now();
        let mut command = shell_command(cmd);
        let mut child = command
            .current_dir(cwd)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|e| PlatformError::Os(e.to_string()))?;

        let stdout = child.stdout.take();
        let stderr = child.stderr.take();
        let (stdout_tx, stdout_rx) = mpsc::channel();
        let (stderr_tx, stderr_rx) = mpsc::channel();
        if let Some(pipe) = stdout {
            thread::spawn(move || {
                let data = read_capped(pipe, EXEC_OUTPUT_MAX);
                let _ = stdout_tx.send(data);
            });
        } else {
            let _ = stdout_tx.send(Vec::new());
        }
        if let Some(pipe) = stderr {
            thread::spawn(move || {
                let data = read_capped(pipe, EXEC_OUTPUT_MAX);
                let _ = stderr_tx.send(data);
            });
        } else {
            let _ = stderr_tx.send(Vec::new());
        }

        loop {
            match child.try_wait() {
                Ok(Some(status)) => {
                    let out = stdout_rx.recv().unwrap_or_default();
                    let err = stderr_rx.recv().unwrap_or_default();
                    return Ok(ExecOutput {
                        code: exit_code(&status),
                        elapsed: start.elapsed(),
                        stdout: out,
                        stderr: err,
                    });
                }
                Ok(None) => {}
                Err(error) => return Err(PlatformError::Os(error.to_string())),
            }
            if start.elapsed() >= timeout {
                let _ = child.kill();
                let _ = child.wait();
                let out = stdout_rx.recv().unwrap_or_default();
                let mut err = stderr_rx.recv().unwrap_or_default();
                // 同参考实现：超时前已经产出的 stdout 照常带回，stderr 前面接一段超时说明。
                let mut prefixed = format!("TIMEOUT after {}s", timeout.as_secs()).into_bytes();
                prefixed.append(&mut err);
                return Ok(ExecOutput {
                    code: -1,
                    elapsed: start.elapsed(),
                    stdout: out,
                    stderr: prefixed,
                });
            }
            thread::sleep(Duration::from_millis(20));
        }
    }

    fn decode_output(&self, bytes: &[u8]) -> String {
        crate::locale::decode_command_output(bytes)
    }

    fn host_name(&self) -> String {
        crate::identity::host_name()
    }

    fn user_name(&self) -> String {
        crate::identity::user_name()
    }

    fn screenshot_png(&self) -> PResult<Vec<u8>> {
        Err(PlatformError::Unsupported("该会话没有截图能力".into()))
    }

    fn msgbox(&self, _text: &str) -> PResult<()> {
        Err(PlatformError::Unsupported("该会话没有消息框能力".into()))
    }

    fn info(&self) -> Map<String, Value> {
        let mut out = Map::new();
        out.insert("platform".into(), std::env::consts::OS.into());
        out.insert(
            "cpu".into(),
            std::thread::available_parallelism()
                .map(|n| n.get())
                .unwrap_or(1)
                .into(),
        );
        out
    }
}

/// 退出码：正常退出取 `code`；类 Unix 上被信号终止时是负的信号号，同参考实现的 `returncode`。
fn exit_code(status: &ExitStatus) -> i32 {
    if let Some(code) = status.code() {
        return code;
    }
    #[cfg(unix)]
    {
        use std::os::unix::process::ExitStatusExt;
        if let Some(signal) = status.signal() {
            return -signal;
        }
    }
    -1
}

fn shell_command(cmd: &str) -> Command {
    // 整条命令必须原样交给 shell。Command::arg 会按 C 运行库的规则把参数里的双引号转义成
    // 反斜杠加引号，cmd.exe 不认这套规则，带引号的命令（dir "C:\Program Files"）会被改坏。
    // 参考实现用 subprocess 的 shell=True，命令串同样是不加转义地交给 cmd /c 的。
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;

        let mut command = Command::new("cmd");
        command.arg("/C").raw_arg(cmd);
        command
    }
    #[cfg(not(windows))]
    {
        let mut command = Command::new("sh");
        command.arg("-c").arg(cmd);
        command
    }
}

/// 读完管道直到 EOF，但只保留前 `cap` 字节；超出部分继续读出并丢弃，
/// 既防止子进程写满管道阻塞，也防止大输出命令把被控端内存撑爆。
fn read_capped<R: Read>(mut reader: R, cap: usize) -> Vec<u8> {
    let mut kept = Vec::new();
    let mut chunk = [0u8; 8192];
    loop {
        match reader.read(&mut chunk) {
            Ok(0) => break,
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => break,
            Ok(n) => {
                let room = cap.saturating_sub(kept.len());
                if room > 0 {
                    kept.extend_from_slice(&chunk[..n.min(room)]);
                }
            }
        }
    }
    kept
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn read_capped_retains_prefix_and_drains_remaining_bytes() {
        let total: Vec<u8> = (0..65_536u32).map(|i| (i % 251) as u8).collect();
        let mut cursor = Cursor::new(total.as_slice());
        let kept = read_capped(&mut cursor, 1024);
        assert_eq!(kept, &total[..1024]);
        // 管道中剩余字节必须全部排空，避免子进程卡在写管道上。
        assert_eq!(cursor.position() as usize, total.len());
    }

    #[test]
    fn read_capped_retries_on_interrupted() {
        struct FlakyReader<'a> {
            interrupts_left: usize,
            inner: Cursor<&'a [u8]>,
        }
        impl Read for FlakyReader<'_> {
            fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
                if self.interrupts_left > 0 {
                    self.interrupts_left -= 1;
                    return Err(std::io::Error::from(std::io::ErrorKind::Interrupted));
                }
                self.inner.read(buf)
            }
        }

        let mut reader = FlakyReader {
            interrupts_left: 2,
            inner: Cursor::new(b"hello world"),
        };
        assert_eq!(read_capped(&mut reader, 64), b"hello world");
    }
}

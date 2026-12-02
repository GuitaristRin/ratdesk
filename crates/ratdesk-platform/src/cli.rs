//! 无图形会话时的 `System` 实现：只有 exec 和 info；截图 / 消息框返回 `Unsupported`（照实上报，不假装成功）。

use std::io::Read;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use ratdesk_core::platform::{ExecOutput, PResult, PlatformError, System};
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
        if let Some(mut pipe) = stdout {
            thread::spawn(move || {
                let mut data = Vec::new();
                let _ = pipe.read_to_end(&mut data);
                let _ = stdout_tx.send(data);
            });
        } else {
            let _ = stdout_tx.send(Vec::new());
        }
        if let Some(mut pipe) = stderr {
            thread::spawn(move || {
                let mut data = Vec::new();
                let _ = pipe.read_to_end(&mut data);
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
                        code: status.code().unwrap_or(-1),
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
                let _out = stdout_rx.recv().unwrap_or_default();
                let mut err = stderr_rx.recv().unwrap_or_default();
                let mut prefixed = format!("TIMEOUT after {}s\n", timeout.as_secs()).into_bytes();
                prefixed.append(&mut err);
                return Ok(ExecOutput {
                    code: -1,
                    elapsed: start.elapsed(),
                    stdout: Vec::new(),
                    stderr: prefixed,
                });
            }
            thread::sleep(Duration::from_millis(20));
        }
    }

    fn decode_output(&self, bytes: &[u8]) -> String {
        String::from_utf8_lossy(bytes).into_owned()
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

fn shell_command(cmd: &str) -> Command {
    #[cfg(windows)]
    {
        let mut command = Command::new("cmd");
        command.arg("/C").arg(cmd);
        command
    }
    #[cfg(not(windows))]
    {
        let mut command = Command::new("sh");
        command.arg("-c").arg(cmd);
        command
    }
}

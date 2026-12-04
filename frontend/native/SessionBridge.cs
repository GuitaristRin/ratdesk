using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace RatDesk.Native;

// Persistent stdio session. Only the selected saved device is resolved by the core.
// Local file paths can only be selected using native dialogs; no generic shell/FS IPC.
internal sealed class SessionBridge(string? fixtureHome) : IDisposable
{
    private readonly SemaphoreSlim gate = new(1, 1);
    private readonly CancellationTokenSource lifetime = new();
    private Process? child;
    private readonly object operationLock = new();
    private CancellationTokenSource? activeTransfer;
    private volatile bool transferCancelled;
    private sealed record TransferProgress(int Index, int Count, long Done, long Total, double Speed);
    private volatile TransferProgress? progress;
    private const int MaxResponse = 64 * 1024 * 1024;
    private static JsonObject Fail(string code) => new() { ["ok"] = false, ["error"] = code };
    private static JsonObject Disconnected() => new() {
        ["ok"] = true, ["state"] = new JsonObject { ["activeId"] = null, ["caps"] = new JsonObject() }
    };
    private static readonly HashSet<string> Operations = new(StringComparer.Ordinal) {
        "connect", "disconnect", "status", "probe", "wake", "files", "mkdir", "delete",
        "upload", "upload_folder", "upload_drop", "download", "terminal", "info", "speed",
        "clip_get", "clip_set", "screen", "save_screen", "desktop_start", "desktop_stop",
        "desktop_frame", "desktop_control", "desktop_input", "progress", "cancel"
    };
    private bool Start()
    {
        var script = Path.Combine(AppContext.BaseDirectory, "core", "ui_session.py");
        var python = Environment.GetEnvironmentVariable("RATDESK_PYTHON");
        if (!File.Exists(script) || (!string.IsNullOrWhiteSpace(python) && (!Path.IsPathFullyQualified(python) || !File.Exists(python)))) return false;
        var info = new ProcessStartInfo(string.IsNullOrWhiteSpace(python) ? "python.exe" : python) {
            UseShellExecute = false, CreateNoWindow = true,
            WorkingDirectory = Path.GetDirectoryName(script)!,
            RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
            StandardInputEncoding = new UTF8Encoding(false), StandardOutputEncoding = Encoding.UTF8
        };
        info.ArgumentList.Add("-B"); info.ArgumentList.Add("-X"); info.ArgumentList.Add("utf8"); info.ArgumentList.Add(script);
        if (fixtureHome is not null) {
            info.Environment["HOME"] = fixtureHome;
            info.Environment["USERPROFILE"] = fixtureHome;
            info.Environment["RATDESK_SESSION_TEST_LOOPBACK"] = "1";
        }
        var process = Process.Start(info);
        if (process is null) return false;
        child = process;
        process.ErrorDataReceived += (_, _) => {}; // Never persist credentials or raw output.
        process.BeginErrorReadLine();
        return true;
    }
    private void Stop()
    {
        var process = child;
        child = null;
        if (process is null) return;
        try {
            try { process.StandardInput.Close(); } catch (IOException) {}
            if (!process.HasExited && !process.WaitForExit(1800)) {
                process.Kill();
                process.WaitForExit(1200);
            }
        } catch (InvalidOperationException) {}
        finally { process.Dispose(); }
    }
    // Called on the UI thread, before taking the asynchronous process gate.
    private static JsonObject? Prepare(JsonObject request, IWin32Window owner, bool test, IReadOnlyList<string>? droppedPaths)
    {
        var op = request["op"]!.GetValue<string>();
        if (request.ContainsKey("local")) return Fail("invalid");
        if (op == "upload_drop") {
            if (test || droppedPaths is null || droppedPaths.Count is < 1 or > 64 || request.Count != 1
                || droppedPaths.Any(p => !Path.IsPathFullyQualified(p) || (!File.Exists(p) && !Directory.Exists(p))))
                return Fail("invalid");
            if (MessageBox.Show(owner, $"上传拖入的 {droppedPaths.Count} 项到远端当前目录？同名文件可能覆盖。\nUpload the dropped items to the current remote folder?",
                "RatDesk", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return Fail("cancelled");
            JsonArray paths = new();
            foreach (var path in droppedPaths) paths.Add(path);
            request["op"] = "upload"; request["paths"] = paths; request["local"] = ".";
        } else if (op is "upload" or "upload_folder") {
            if (test) return Fail("unsupported");
            if (request.ContainsKey("paths")) return Fail("invalid");
            JsonArray paths = new();
            if (op == "upload") {
                using var dialog = new OpenFileDialog { Multiselect = true, Title = "选择上传文件 / Upload files", CheckFileExists = true };
                if (dialog.ShowDialog(owner) != DialogResult.OK) return Fail("cancelled");
                foreach (var path in dialog.FileNames) paths.Add(path);
            } else {
                using var dialog = new FolderBrowserDialog { Description = "选择上传文件夹 / Upload folder" };
                if (dialog.ShowDialog(owner) != DialogResult.OK) return Fail("cancelled");
                paths.Add(dialog.SelectedPath);
            }
            request["op"] = "upload"; request["paths"] = paths; request["local"] = ".";
        } else if (op == "download") {
            if (test) return Fail("unsupported");
            if (request["paths"] is not JsonArray paths || paths.Count == 0 || paths.Count > 64) return Fail("invalid");
            using var dialog = new FolderBrowserDialog { Description = "选择下载位置 / Download to folder" };
            if (dialog.ShowDialog(owner) != DialogResult.OK) return Fail("cancelled");
            if (MessageBox.Show(owner, "同名文件可能被续传或覆盖。继续下载？\nExisting files may be resumed or overwritten. Continue?",
                    "RatDesk", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return Fail("cancelled");
            request["local"] = dialog.SelectedPath;
        } else if (op == "save_screen") {
            if (test) return Fail("unsupported");
            using var dialog = new SaveFileDialog { Filter = "PNG image|*.png", FileName = "ratdesk-screenshot.png", DefaultExt = "png", OverwritePrompt = true };
            if (dialog.ShowDialog(owner) != DialogResult.OK) return Fail("cancelled");
            request["local"] = dialog.FileName;
        } else if (op == "clip_set") {
            if (test) return Fail("unsupported");
            if (request.ContainsKey("text")) return Fail("invalid");
            if (!Clipboard.ContainsText()) return Fail("clipboard_empty");
            request["text"] = Clipboard.GetText();
        }
        return null;
    }
    private static int TimeoutSeconds(string op) => op switch {
        "connect" => 55, "status" => 25, "probe" => 40, "desktop_frame" => 12,
        "terminal" => 85, "speed" or "upload" or "upload_folder" or "upload_drop" or "download" => 600, _ => 40
    };
    internal async Task<JsonObject> RequestAsync(JsonElement payload, IWin32Window owner, IReadOnlyList<string>? droppedPaths = null)
    {
        if (payload.ValueKind != JsonValueKind.Object || payload.GetRawText().Length > 1024 * 1024
            || JsonNode.Parse(payload.GetRawText()) is not JsonObject request
            || request["op"]?.GetValue<string>() is not string op || !Operations.Contains(op)) return Fail("invalid");
        if (fixtureHome is not null && op == "desktop_start") return Fail("unsupported"); // Do not capture the user's real screen in a native UI test.
        if (op == "progress") {
            var value = progress;
            return new JsonObject { ["ok"] = true, ["progress"] = value is null ? null : new JsonObject {
                ["index"] = value.Index, ["count"] = value.Count, ["done"] = value.Done, ["total"] = value.Total, ["speed"] = value.Speed
            }};
        }
        if (op == "cancel") {
            CancellationTokenSource? pending;
            lock(operationLock) { pending = activeTransfer; if(pending is not null) transferCancelled = true; }
            try { pending?.Cancel(); } catch(ObjectDisposedException) {}
            return new JsonObject { ["ok"] = true };
        }
        try {
            if (Prepare(request, owner, fixtureHome is not null, droppedPaths) is JsonObject preparation) return preparation;
        } catch (Exception ex) when (ex is InvalidOperationException or System.Runtime.InteropServices.ExternalException) { return Fail("local_error"); }
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        timeout.CancelAfter(TimeSpan.FromSeconds(TimeoutSeconds(op)));
        var entered = false;
        var transfer = op is "upload" or "upload_folder" or "upload_drop" or "download" or "speed";
        try {
            await gate.WaitAsync(timeout.Token).ConfigureAwait(false);
            entered = true;
            if (transfer) lock(operationLock) { activeTransfer = timeout; transferCancelled = false; progress = null; }
            if (child?.HasExited == true) Stop();
            if (child is null) {
                if (op is "status" or "disconnect") return Disconnected();
                if (op is not ("connect" or "probe" or "wake")) return Fail("not_connected");
                if (!Start()) return Fail("python_start");
            }
            var process = child!;
            var line = request.ToJsonString();
            if (Encoding.UTF8.GetByteCount(line) > 1024 * 1024) return Fail("invalid");
            await process.StandardInput.WriteLineAsync(line.AsMemory(), timeout.Token).ConfigureAwait(false);
            await process.StandardInput.FlushAsync(timeout.Token).ConfigureAwait(false);
            while (true) {
                var response = await process.StandardOutput.ReadLineAsync(timeout.Token).ConfigureAwait(false);
                if (response is null || response.Length > MaxResponse || JsonNode.Parse(response) is not JsonObject result)
                    throw new InvalidDataException();
                if (result["progress"] is JsonObject p) {
                    if (transfer) progress = new(p["index"]!.GetValue<int>(), p["count"]!.GetValue<int>(),
                        p["done"]!.GetValue<long>(),p["total"]!.GetValue<long>(),p["speed"]!.GetValue<double>());
                    continue;
                }
                if (result["ok"] is null) throw new InvalidDataException();
                if (op == "disconnect") Stop();
                return result;
            }
        } catch (OperationCanceledException) {
            if (entered) Stop();
            return Fail(transfer && transferCancelled ? "cancelled_session" : "session_timeout");
        } catch (Exception ex) when (ex is IOException or InvalidOperationException or JsonException or System.ComponentModel.Win32Exception) {
            if (entered) Stop();
            return Fail("connection_lost");
        } finally {
            if (entered && transfer) lock(operationLock) { activeTransfer = null; progress = null; }
            if (entered) gate.Release();
        }
    }
    public void Dispose()
    {
        lifetime.Cancel();
        if (gate.Wait(TimeSpan.FromSeconds(3))) {
            try { Stop(); } finally { gate.Release(); }
        }
    }
}

using System.Diagnostics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace RatDesk.Native;

internal sealed class HostBridge(string? fixtureHome)
{
    private const int MaxResponse = 2 * 1024 * 1024;
    private readonly SemaphoreSlim gate = new(1, 1);
    private string Script => Path.Combine(AppContext.BaseDirectory, "core", "ratdesk.py");
    private ProcessStartInfo HostbookCommand()
    {
        var python = Environment.GetEnvironmentVariable("RATDESK_PYTHON");
        if (string.IsNullOrWhiteSpace(python)) python = null;
        if (python is not null && (!Path.IsPathFullyQualified(python) || !File.Exists(python)))
            throw new InvalidOperationException("storage");
        if (!File.Exists(Script)) throw new InvalidOperationException("storage");
        var info = new ProcessStartInfo(python ?? "python.exe") {
            UseShellExecute = false, CreateNoWindow = true,
            WorkingDirectory = Path.GetDirectoryName(Script)!
        };
        info.ArgumentList.Add("-B");
        info.ArgumentList.Add(Script);
        info.ArgumentList.Add("ui-hosts");
        if (fixtureHome is not null) {
            info.Environment["USERPROFILE"] = fixtureHome;
            info.Environment["HOME"] = fixtureHome;
        }
        return info;
    }
    private static JsonObject Failure(string code) => new() { ["ok"] = false, ["error"] = code };
    private static async Task<string> ReadBounded(StreamReader reader, CancellationToken token)
    {
        var builder = new StringBuilder();
        var buffer = new char[4096];
        while (true) {
            var count = await reader.ReadAsync(buffer.AsMemory(), token);
            if (count == 0) return builder.ToString();
            if (builder.Length + count > MaxResponse) throw new InvalidDataException("Oversize response");
            builder.Append(buffer, 0, count);
        }
    }
    internal async Task<JsonObject> RequestAsync(JsonElement payload)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(12));
        var entered = false;
        Process? child = null;
        try {
            if (payload.ValueKind != JsonValueKind.Object || !payload.TryGetProperty("op", out var value))
                return Failure("invalid");
            var op = value.GetString();
            if (op is not ("list" or "add" or "update" or "remove")) return Failure("invalid");
            var content = payload.GetRawText();
            if (Encoding.UTF8.GetByteCount(content) > 65536) return Failure("invalid");
            await gate.WaitAsync(timeout.Token);
            entered = true;
            var info = HostbookCommand();
            info.RedirectStandardInput = true;
            info.RedirectStandardOutput = true;
            info.RedirectStandardError = true;
            info.StandardInputEncoding = new UTF8Encoding(false);
            info.StandardOutputEncoding = Encoding.UTF8;
            child = Process.Start(info) ?? throw new InvalidOperationException();
            var output = ReadBounded(child.StandardOutput, timeout.Token);
            var errors = ReadBounded(child.StandardError, timeout.Token);
            await child.StandardInput.WriteAsync(content.AsMemory(), timeout.Token);
            child.StandardInput.Close();
            await child.WaitForExitAsync(timeout.Token);
            var response = await output;
            await errors; // Never echo Python stderr or raw data to the WebView.
            if (child.ExitCode != 0 || JsonNode.Parse(response) is not JsonObject json || json["ok"] is null)
                return Failure("storage");
            return json;
        } catch { return Failure("storage"); }
        finally {
            if (child is not null) {
                try { if (!child.HasExited) child.Kill(); } catch (InvalidOperationException) { }
                child.Dispose();
            }
            if (entered) gate.Release();
        }
    }
}

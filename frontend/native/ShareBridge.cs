using System.Diagnostics;
using System.Security.Cryptography;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace RatDesk.Native;

// Owns exactly one child created by this window; EOF also stops it if the host crashes.
internal sealed class ShareBridge(string? fixtureHome) : IDisposable
{
    private readonly SemaphoreSlim gate = new(1, 1);
    private readonly CancellationTokenSource lifetime = new();
    private Process? child;
    private JsonObject? running;
    private int lastPort = fixtureHome is null ? 47777 : TestPort();
    private static int TestPort()
    {
        var reservation = new TcpListener(IPAddress.Loopback, 0);
        reservation.Start();
        try { return ((IPEndPoint)reservation.LocalEndpoint).Port; }
        finally { reservation.Stop(); }
    }
    private static JsonObject Fail(string code) => new() { ["ok"] = false, ["error"] = code };
    private JsonObject Status()
    {
        if (child?.HasExited == true) {
            child.Dispose(); child = null; running = null;
        }
        return new() {
            ["ok"] = true,
            ["state"] = running?.DeepClone() ?? new JsonObject { ["running"] = false, ["port"] = lastPort }
        };
    }
    private bool Stop()
    {
        var process = child;
        if (process is null) { running = null; return true; }
        try {
            try { process.StandardInput.Close(); } catch (IOException) { }
            if (!process.WaitForExit(2000)) {
                process.Kill(); // This exact owned child only.
                if (!process.WaitForExit(1000)) return false;
            }
        } catch (InvalidOperationException) {
            if (!process.HasExited) return false;
        } catch (System.ComponentModel.Win32Exception) {
            if (!process.HasExited) return false;
        }
        process.Dispose(); child = null; running = null;
        return true;
    }
    internal async Task<JsonObject> RequestAsync(JsonElement request)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        timeout.CancelAfter(TimeSpan.FromSeconds(22));
        var entered = false;
        try {
            if (request.ValueKind != JsonValueKind.Object || !request.TryGetProperty("op", out var opNode))
                return Fail("invalid");
            var op = opNode.GetString();
            if (op is not ("status" or "start" or "stop")) return Fail("invalid");
            var properties = request.EnumerateObject().Count();
            if (properties != (op == "start" ? 2 : 1)) return Fail("invalid");
            await gate.WaitAsync(timeout.Token).ConfigureAwait(false);
            entered = true;
            if (op == "status") return Status();
            if (op == "stop") {
                return await Task.Run(Stop).ConfigureAwait(false) ? Status() : Fail("share_stop");
            }
            if (Status()["state"]?["running"]?.GetValue<bool>() == true) return Fail("busy");
            if (!request.TryGetProperty("port", out var portNode) || !portNode.TryGetInt32(out var port)
                || port < 1 || port > 65535) return Fail("invalid");
            lastPort = port;
            var script = Path.Combine(AppContext.BaseDirectory, "core", "ratdesk.py");
            var python = Environment.GetEnvironmentVariable("RATDESK_PYTHON");
            if ((!string.IsNullOrWhiteSpace(python) && (!Path.IsPathFullyQualified(python) || !File.Exists(python))) || !File.Exists(script))
                return Fail("share_start");
            var password = Convert.ToHexString(RandomNumberGenerator.GetBytes(12)).ToLowerInvariant();
            var info = new ProcessStartInfo(python ?? "python.exe") {
                UseShellExecute = false, CreateNoWindow = true,
                WorkingDirectory = Path.GetDirectoryName(script)!,
                RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
                StandardInputEncoding = new UTF8Encoding(false), StandardOutputEncoding = Encoding.UTF8
            };
            info.ArgumentList.Add("-B"); info.ArgumentList.Add(script); info.ArgumentList.Add("ui-share");
            if (fixtureHome is not null) {
                // The actual end-to-end native test cannot bind any external interface.
                info.Environment["HOME"] = fixtureHome;
                info.Environment["USERPROFILE"] = fixtureHome;
                info.Environment["RATDESK_SERVE_LISTEN"] = "127.0.0.1";
            }
            var process = Process.Start(info) ?? throw new InvalidOperationException();
            child = process;
            process.ErrorDataReceived += (_, _) => {}; // Drain diagnostics without persisting or returning secrets.
            process.BeginErrorReadLine();
            // Password is sent only on the local pipe, never via command-line arguments.
            var line = JsonSerializer.Serialize(new { port, password });
            await process.StandardInput.WriteLineAsync(line.AsMemory(), timeout.Token).ConfigureAwait(false);
            await process.StandardInput.FlushAsync(timeout.Token).ConfigureAwait(false);
            var response = await process.StandardOutput.ReadLineAsync(timeout.Token).ConfigureAwait(false);
            if (response is null || response.Length > 8192 || JsonNode.Parse(response) is not JsonObject result)
                throw new InvalidDataException();
            if (result["ok"]?.GetValue<bool>() != true) {
                var error = result["error"]?.GetValue<string>() == "port_busy" ? "port_busy" : "share_start";
                await Task.Run(Stop).ConfigureAwait(false);
                return Fail(error);
            }
            if (result["port"]?.GetValue<int>() != port || result["ident"] is null || result["ips"] is not JsonArray ips || ips.Count == 0 || process.HasExited)
                throw new InvalidDataException();
            var addresses = NetworkAddressCatalog.Describe(ips.Select(ip => ip?.GetValue<string>() ?? ""));
            running = new() {
                ["running"] = true, ["port"] = port, ["ips"] = ips.DeepClone(),
                ["addresses"] = NetworkAddressCatalog.ToJson(addresses),
                ["ident"] = result["ident"]!.DeepClone(), ["password"] = password
            };
            return Status();
        } catch {
            if (entered) await Task.Run(Stop).ConfigureAwait(false);
            return Fail("share_start");
        } finally { if (entered) gate.Release(); }
    }
    public void Dispose()
    {
        lifetime.Cancel(); // Startup waiting on the pipe is cancellable.
        if (gate.Wait(TimeSpan.FromSeconds(5))) {
            try { Stop(); }
            finally { gate.Release(); }
        }
        // If cancellation raced a startup, that request closes the child itself.
    }
}

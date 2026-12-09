using System.Text.Json;
using Clipboard.Windows.Core;

namespace Clipboard.Windows.Tests;

/// <summary>
/// Joins a local relay with a pairing code and reports what it sees, one JSON line per change.
/// windows/e2e/relay-e2e.mjs plays the phone. Commands on stdin: `local TEXT` (a copy made on
/// this PC), `quit`.
/// </summary>
internal static class EndToEnd
{
    public static async Task<int> Run(string baseUrl, string inviteFile)
    {
        var code = File.ReadAllText(inviteFile).Trim();
        File.Delete(inviteFile);
        var dir = Path.Combine(Path.GetTempPath(), "clipwin-e2e-" + Guid.NewGuid().ToString("N"));
        var board = new FakeClipboard();
        using var client = new SyncClient(new DiskStore(dir), new MemoryVault(), board);
        var gate = new object();
        void Report(string why)
        {
            lock (gate)
            {
                var line = JsonSerializer.Serialize(new
                {
                    why,
                    id = client.Identity?.Id,
                    status = client.Status,
                    connected = client.Connected,
                    notice = client.Notice,
                    peers = client.Peers.Select(p => p.Name).ToArray(),
                    clipboardText = board.Text,
                    clipboardImage = board.Image is null ? null : SyncCrypto.Sha256(board.Image),
                    writes = board.Writes,
                    clips = client.State.Clips.Select(c => new { c.Text, c.Source, c.Local, c.Pinned, c.SharedPinned, c.Label, image = c.Image?.Sha256, file = c.Image is null ? (bool?)null : client.Store.HasImage(c.Image) }).ToArray(),
                    requests = client.RequestLog.ToArray(),
                    pinOrder = client.State.PinnedInOrder().Select(c => c.Text).ToArray(),
                });
                Console.WriteLine(line);
            }
        }
        client.Changed += () => Report("changed");
        await client.JoinAsync(code, "Windows test", allowLocal: true);
        Report("joined");
        string? command;
        while ((command = await Task.Run(Console.ReadLine)) is not null)
        {
            if (command == "quit") break;
            if (command.StartsWith("local "))
            {
                var text = command[6..];
                board.External(text);
                client.LocalText(text, board.Version);
            }
            Report("command");
        }
        client.Stop();
        try { Directory.Delete(dir, true); } catch (IOException) { }
        return 0;
    }
}

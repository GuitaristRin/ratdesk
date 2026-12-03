using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;

namespace RatDesk.Native;

// Describes only the addresses advertised by the running Python listener. This
// is local interface metadata, not a network probe, and never changes routes.
internal static class NetworkAddressCatalog
{
    internal sealed record Candidate(string Ip, string Name, string Description,
        bool Up, bool? Hardware, bool Gateway);

    // Windows SDK netioapi.h MIB_IF_ROW2. Preserve the complete native layout;
    // the HardwareInterface flag is bit 0 of InterfaceAndOperStatusFlags.
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct IfRow
    {
        public ulong Luid;
        public uint Index;
        public Guid InterfaceGuid;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 257)] public string Alias;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 257)] public string Description;
        public uint PhysicalAddressLength;
        [MarshalAs(UnmanagedType.ByValArray, SizeConst = 32)] public byte[] PhysicalAddress;
        [MarshalAs(UnmanagedType.ByValArray, SizeConst = 32)] public byte[] PermanentPhysicalAddress;
        public uint Mtu, Type, TunnelType, MediaType, PhysicalMediumType, AccessType, DirectionType;
        public byte Flags;
        public uint OperStatus, AdminStatus, MediaConnectState;
        public Guid NetworkGuid;
        public uint ConnectionType;
        [MarshalAs(UnmanagedType.ByValArray, SizeConst = 20)] public ulong[] Counters;
    }

    [DllImport("iphlpapi.dll", ExactSpelling = true)]
    private static extern uint GetIfEntry2(ref IfRow row);

    private static bool? IsHardware(int index)
    {
        if (index <= 0) return null;
        var row = new IfRow {
            Index = (uint)index, Alias = "", Description = "",
            PhysicalAddress = new byte[32], PermanentPhysicalAddress = new byte[32],
            Counters = new ulong[20]
        };
        try { return GetIfEntry2(ref row) == 0 ? (row.Flags & 1) != 0 : null; }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException or MarshalDirectiveException) {
            return null;
        }
    }

    private static int Rank(Candidate candidate)
    {
        if (IPAddress.TryParse(candidate.Ip, out var ip)) {
            if (IPAddress.IsLoopback(ip)) return 90;
            var octets = ip.GetAddressBytes();
            if (octets.Length == 4 && octets[0] == 169 && octets[1] == 254) return 80;
        }
        if (!candidate.Up) return 60;
        if (candidate.Hardware == true) return candidate.Gateway ? 0 : 10;
        if (candidate.Gateway) return 20;
        return candidate.Hardware is null ? 30 : 40;
    }

    internal static Candidate[] Order(IEnumerable<Candidate> candidates) =>
        candidates.OrderBy(Rank).ThenBy(x => x.Name, StringComparer.OrdinalIgnoreCase)
            .ThenBy(x => x.Ip, StringComparer.Ordinal).DistinctBy(x => x.Ip).ToArray();

    internal static Candidate[] Describe(IEnumerable<string> advertised)
    {
        var ips = advertised.Where(x => !string.IsNullOrWhiteSpace(x))
            .Distinct(StringComparer.Ordinal).ToArray();
        var pending = new HashSet<string>(ips, StringComparer.Ordinal);
        var found = new List<Candidate>();
        try {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces()) {
                try {
                    var properties = nic.GetIPProperties();
                    var hardware = IsHardware(properties.GetIPv4Properties()?.Index ?? 0);
                    var gateway = properties.GatewayAddresses.Any(x =>
                        x.Address.AddressFamily == AddressFamily.InterNetwork && !x.Address.Equals(IPAddress.Any));
                    foreach (var address in properties.UnicastAddresses) {
                        if (address.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                        var value = address.Address.ToString();
                        if (!ips.Contains(value, StringComparer.Ordinal)) continue;
                        found.Add(new(value, nic.Name, nic.Description,
                            nic.OperationalStatus == OperationalStatus.Up, hardware, gateway));
                        pending.Remove(value);
                    }
                } catch (NetworkInformationException) { /* Preserve unknown addresses below. */ }
            }
        } catch (NetworkInformationException) { /* Sharing works even if metadata is unavailable. */ }
        found.AddRange(pending.Select(ip => new Candidate(ip, "", "", false, null, false)));
        return Order(found);
    }

    internal static JsonArray ToJson(IEnumerable<Candidate> candidates)
    {
        var array = new JsonArray();
        foreach (var item in candidates) array.Add(new JsonObject {
            ["ip"] = item.Ip, ["name"] = item.Name, ["description"] = item.Description
        });
        return array;
    }

    internal static bool VerifyRanking()
    {
        var result = Order(new[] {
            new Candidate("203.0.113.30", "Virtual tunnel", "", true, false, true),
            new Candidate("192.0.2.20", "Ethernet", "", true, true, true),
            new Candidate("198.51.100.12", "Wi-Fi", "", true, true, false),
            new Candidate("203.0.113.40", "Disconnected", "", false, true, true),
            new Candidate("127.0.0.1", "Loopback", "", true, false, false),
            new Candidate("192.0.2.20", "Virtual duplicate", "", true, false, true)
        });
        return Marshal.SizeOf<IfRow>() == 1352
            && result.Select(x => x.Ip).SequenceEqual(new[] {
                "192.0.2.20", "198.51.100.12", "203.0.113.30", "203.0.113.40", "127.0.0.1"
            });
    }
}

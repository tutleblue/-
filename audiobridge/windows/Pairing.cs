using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace AudioBridge.Win;

/// <summary>
/// 이 PC에 연결해도 된다고 사용자가 허용한 기기 목록 (PROTOCOL.md §2.1).
/// 허용할 때 기기마다 무작위 토큰을 하나 주고, 다음부터는 토큰을 그대로 보내지 않고 질문값(nonce)에 대한 HMAC으로 확인한다.
/// 화면(WPF)과 무관해서 sim/pairing 시험이 그대로 쓴다.
/// </summary>
public sealed class PairingStore
{
    private sealed record Device(string Name, string Token);
    private sealed record Saved(string PcId, Dictionary<string, Device> Devices);

    private const int MaxDevices = 64;
    private readonly string _path;
    private readonly object _gate = new();
    private readonly Dictionary<string, Device> _devices = new();

    public string PcId { get; private set; } = NewSecret(16);

    public PairingStore(string path)
    {
        _path = path;
        try
        {
            if (!File.Exists(path)) return;
            var saved = JsonSerializer.Deserialize<Saved>(File.ReadAllText(path));
            if (saved == null || string.IsNullOrEmpty(saved.PcId) || saved.Devices == null) return;
            PcId = saved.PcId;
            foreach (var (id, device) in saved.Devices)
                if (IsValidId(id) && device?.Token?.Length >= 32) _devices[id] = device;
        }
        catch
        {
            // 읽을 수 없으면 아무도 허용하지 않은 상태로 시작한다 (다시 물어본다)
        }
    }

    public int Count { get { lock (_gate) return _devices.Count; } }

    public bool Knows(string? deviceId)
    {
        if (deviceId == null) return false;
        lock (_gate) return _devices.ContainsKey(deviceId);
    }

    /// <summary>허용한 기기로 저장하고 새 토큰을 돌려준다.</summary>
    public string Approve(string deviceId, string name)
    {
        if (!IsValidId(deviceId)) throw new ArgumentException("deviceId");
        string token = NewSecret(32);
        lock (_gate)
        {
            if (_devices.Count >= MaxDevices && !_devices.ContainsKey(deviceId)) _devices.Remove(_devices.Keys.First());
            _devices[deviceId] = new Device(name, token);
            Save();
        }
        return token;
    }

    public bool Verify(string? deviceId, string nonce, string? proof)
    {
        if (deviceId == null || string.IsNullOrEmpty(proof)) return false;
        Device? device;
        lock (_gate) _devices.TryGetValue(deviceId, out device);
        if (device == null) return false;
        return CryptographicOperations.FixedTimeEquals(
            Encoding.ASCII.GetBytes(Proof(device.Token, nonce)), Encoding.ASCII.GetBytes(proof));
    }

    public void Clear()
    {
        lock (_gate)
        {
            _devices.Clear();
            Save();
        }
    }

    private void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(_path)!);
            string temp = _path + ".tmp";
            File.WriteAllText(temp, JsonSerializer.Serialize(new Saved(PcId, _devices)));
            File.Move(temp, _path, true);
        }
        catch
        {
            // 저장하지 못하면 이번 실행 동안만 기억한다
        }
    }

    /// <summary>HMAC-SHA256(토큰, 질문값)의 소문자 16진수 — android/.../net/Pairing.kt와 같은 값</summary>
    public static string Proof(string token, string nonce) =>
        Convert.ToHexString(HMACSHA256.HashData(Encoding.UTF8.GetBytes(token), Encoding.UTF8.GetBytes(nonce))).ToLowerInvariant();

    public static string NewSecret(int bytes) =>
        Convert.ToHexString(RandomNumberGenerator.GetBytes(bytes)).ToLowerInvariant();

    public static bool IsValidId(string? id) =>
        id is { Length: >= 8 and <= 64 } && id.All(c => char.IsAsciiLetterOrDigit(c) || c == '-');
}

/// <summary>이미 연결된 기기가 있을 때 새 연결을 받을지 정한다.</summary>
public static class SessionPolicy
{
    /// <param name="currentId">지금 연결된 기기의 ID (옛 앱이면 null), currentIp 그 주소. 연결이 없으면 둘 다 null</param>
    /// <returns>같은 기기가 다시 붙는 경우만 true (Wi-Fi가 끊겼다 돌아온 상황)</returns>
    public static bool MayReplace(string? currentId, string currentIp, string? newId, string newIp) =>
        currentId != null || newId != null ? currentId == newId : currentIp == newIp;
}

using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace AudioBridge.Win;

/// <summary>
/// TCP JSON-lines control server described in PROTOCOL.md.
/// 연결한 기기는 사용자가 이 PC에서 허용한 뒤에만 소리를 주고받을 수 있고(§2.1), 이미 연결된 기기가 있으면
/// 다른 기기가 그 연결을 빼앗지 못한다. 같은 기기의 재접속만 자리를 넘겨받는다.
/// </summary>
public sealed class ControlServer
{
    /// <summary>화면에서 허용 여부를 묻는다. 인자: 기기 이름, 주소, 묻는 중에 연결이 끊기면 취소되는 토큰</summary>
    public delegate Task<bool> AskApproval(string name, string address, CancellationToken cancelled);

    private const int MaxWaiting = 8;
    private const long DeniedForMs = 60_000;
    private readonly PairingStore _pairing;
    private readonly AskApproval _askApproval;
    private readonly object _gate = new();
    private readonly Dictionary<IPAddress, long> _deniedUntil = new();
    private int _waiting;
    private readonly int _ctlPort;
    private readonly int _modeAPort;
    private readonly int _modeBPort;
    private Session? _current;

    public ControlServer(int ctlPort, int modeAPort, int modeBPort, PairingStore pairing, AskApproval askApproval)
    {
        _pairing = pairing;
        _askApproval = askApproval;
        _ctlPort = ctlPort;
        _modeAPort = modeAPort;
        _modeBPort = modeBPort;
    }

    public void Run()
    {
        TcpListener listener;
        try
        {
            listener = new TcpListener(IPAddress.Any, _ctlPort);
            listener.Start();
        }
        catch (SocketException)
        {
            Console.WriteLine($"[오류] 제어 포트 {_ctlPort}을(를) 이미 사용 중입니다. --ctl-port 옵션으로 다른 포트를 지정하세요.");
            return;
        }

        Console.WriteLine($"[대기] TCP {_ctlPort} · Android의 기기 목록에서 이 PC를 선택하세요.");
        while (true)
        {
            TcpClient client;
            try
            {
                client = listener.AcceptTcpClient();
            }
            catch
            {
                return;
            }
            lock (_gate)
            {
                if (_waiting >= MaxWaiting)
                {
                    client.Close();
                    continue;
                }
                _waiting++;
            }
            try
            {
                new Session(this, client, _modeAPort, _modeBPort).Start();
            }
            catch
            {
                lock (_gate) _waiting--;
                client.Close();
            }
        }
    }

    /// <summary>다른 기기가 쓰고 있으면 false. 같은 기기의 옛 연결이면 받을 수 있다.</summary>
    private bool HasRoomFor(Session session)
    {
        lock (_gate)
            return _current is not { } c || SessionPolicy.MayReplace(c.DeviceId, c.Address.ToString(), session.DeviceId, session.Address.ToString());
    }

    private bool TryAdopt(Session session)
    {
        Session? old;
        lock (_gate)
        {
            if (!HasRoomFor(session)) return false;
            old = _current;
            _current = session;
        }
        old?.Close();
        return true;
    }

    private bool WasDenied(IPAddress address)
    {
        lock (_gate) return _deniedUntil.TryGetValue(address, out long until) && Environment.TickCount64 < until;
    }

    private void RememberDenied(IPAddress address)
    {
        lock (_gate) _deniedUntil[address] = Environment.TickCount64 + DeniedForMs;
    }

    private void OnClosed(Session session)
    {
        lock (_gate)
        {
            _waiting -= session.TakeWaitingSlot() ? 1 : 0;
            if (!ReferenceEquals(_current, session)) return;
            _current = null;
        }
        Console.WriteLine("[연결] 휴대폰 연결 종료");
    }

    private sealed class Session
    {
        private readonly ControlServer _server;
        private readonly string _nonce = PairingStore.NewSecret(16);
        private readonly CancellationTokenSource _cancelled = new();
        private string _name = "알 수 없음";
        private bool _helloSeen;
        private volatile bool _asking;
        private bool _waitingSlot = true;
        /** 사용자가 허용한 기기로 확인됐다 — 그 전에는 소리와 관련된 어떤 요청도 처리하지 않는다 */
        private volatile bool _accepted;
        public string? DeviceId { get; private set; }
        public IPAddress Address => _phone;

        private readonly TcpClient _client;
        private readonly int _modeAPort;
        private readonly int _modeBPort;
        private readonly IPAddress _phone;
        private readonly StreamWriter _writer;
        private readonly StreamReader _reader;
        private readonly object _sendLock = new();
        private readonly ClockSync _clock = new();
        private volatile bool _closed;
        private readonly long _openedMs = Environment.TickCount64;
        private long _lastPongMs = Environment.TickCount64;
        private ModeASender? _senderA;
        private ModeBPlayer? _playerB;

        public Session(ControlServer server, TcpClient client, int modeAPort, int modeBPort)
        {
            _server = server;
            _client = client;
            _modeAPort = modeAPort;
            _modeBPort = modeBPort;
            _client.NoDelay = true;
            _phone = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
            var stream = client.GetStream();
            _writer = new StreamWriter(stream, new UTF8Encoding(false)) { NewLine = "\n" };
            _reader = new StreamReader(stream, Encoding.UTF8);
        }

        public void Start()
        {
            new Thread(ReadLoop) { IsBackground = true, Name = "ab-ctl-read" }.Start();
            new Thread(PingLoop) { IsBackground = true, Name = "ab-ctl-ping" }.Start();
            new Thread(ClockLoop) { IsBackground = true, Name = "ab-ctl-clock" }.Start();
            new Thread(NeedLoop) { IsBackground = true, Name = "ab-ctl-need" }.Start();
        }

        /// <summary>대기 자리를 돌려줄 차례면 true (한 번만).</summary>
        public bool TakeWaitingSlot()
        {
            bool had = _waitingSlot;
            _waitingSlot = false;
            return had;
        }

        private void ReadLoop()
        {
            try
            {
                while (!_closed)
                {
                    string? line = _reader.ReadLine();
                    if (line == null || line.Length > 4096) break;
                    JsonDocument doc;
                    try { doc = JsonDocument.Parse(line); }
                    catch { continue; }
                    using (doc) Handle(doc.RootElement);
                }
            }
            catch
            {
                // The close path below updates the UI and releases audio resources.
            }
            Close();
        }

        private void HandleHello(JsonElement message)
        {
            if (_helloSeen) return;
            _helloSeen = true;
            string name = GetString(message, "name") ?? _name;
            _name = name.Length > 40 ? name[..40] : name;
            string? id = GetString(message, "deviceId");
            DeviceId = PairingStore.IsValidId(id) ? id : null;
            if (!_server.HasRoomFor(this)) Refuse("busy", "이 PC는 다른 기기와 연결돼 있어요");
            else if (_server._pairing.Knows(DeviceId))
                Send(new { type = "pair", action = "challenge", pcId = _server._pairing.PcId, nonce = _nonce });
            else Ask();
        }

        private void HandlePair(JsonElement message)
        {
            if (!_helloSeen || _accepted || _asking || GetString(message, "action") != "proof") return;
            if (_server._pairing.Verify(DeviceId, _nonce, GetString(message, "proof"))) Accept();
            else Ask(); // 앱을 다시 깔아 토큰을 잃은 경우 등 — 다시 물어본다
        }

        private void Ask()
        {
            if (_server.WasDenied(_phone))
            {
                Refuse("denied", "PC에서 연결을 허용하지 않았어요");
                return;
            }
            _asking = true;
            Send(new { type = "pair", action = "wait" });
            Task.Run(async () =>
            {
                bool allowed;
                try { allowed = await _server._askApproval(_name, _phone.ToString(), _cancelled.Token); }
                catch { allowed = false; }
                if (_closed) return;
                if (!allowed)
                {
                    _server.RememberDenied(_phone);
                    Refuse("denied", "PC에서 연결을 허용하지 않았어요");
                    return;
                }
                if (DeviceId != null)
                    Send(new { type = "pair", action = "grant", pcId = _server._pairing.PcId, token = _server._pairing.Approve(DeviceId, _name) });
                Accept();
            });
        }

        private void Accept()
        {
            if (!_server.TryAdopt(this))
            {
                Refuse("busy", "이 PC는 다른 기기와 연결돼 있어요");
                return;
            }
            if (_closed) // 허용을 기다리는 사이 끊겼다 — 자리를 돌려준다
            {
                _server.OnClosed(this);
                return;
            }
            lock (_server._gate) _server._waiting -= TakeWaitingSlot() ? 1 : 0;
            _accepted = true;
            Console.WriteLine($"[연결] 휴대폰 연결 · {_phone}");
            Send(new { type = "hello", name = Config.Name, version = Protocol.Version, kind = "pc" });
        }

        private void Refuse(string code, string text)
        {
            Send(new { type = "error", code, message = text });
            Close();
        }

        private void Handle(JsonElement message)
        {
            string? type = GetString(message, "type");
            if (!_accepted && type is not ("hello" or "pair" or "ping" or "pong" or "bye")) return;
            switch (type)
            {
                case "hello":
                    if (GetInt(message, "version", -1) != Protocol.Version)
                    {
                        Send(new { type = "error", message = "프로토콜 버전이 다릅니다. 두 기기의 앱을 업데이트하세요." });
                        Close();
                        return;
                    }
                    HandleHello(message);
                    break;
                case "pair":
                    HandlePair(message);
                    break;
                case "ping":
                    Send(new { type = "pong" });
                    break;
                case "pong":
                    _lastPongMs = Environment.TickCount64;
                    break;
                case "clk":
                    if (message.TryGetProperty("t1", out _))
                    {
                        _clock.OnReply(GetLong(message, "t0", 0), GetLong(message, "t1", 0));
                    }
                    else
                    {
                        Send(new { type = "clk", t0 = GetLong(message, "t0", 0), t1 = Clock.Us });
                    }
                    break;
                case "bye":
                    Close();
                    break;
                case "vol":
                    _playerB?.SetGain(GetInt(message, "gain", 100));
                    break;
                case "modeA":
                    HandleModeA(message);
                    break;
                case "modeB":
                    HandleModeB(message);
                    break;
                case "delay":
                    _playerB?.SetDelayMs(GetInt(message, "ms", Protocol.DefaultPlayoutDelayMs),
                        GetLong(message, "at", 0) is > 0 and var at ? at : null);
                    break;
                case "sync":
                    HandleSync(message);
                    break;
            }
        }

        /// <summary>스피커 소리 맞추기: 소스 폰이 정한 시각에 시험음을 내고(재생 경로 그대로), 결과 보정값을 저장한다.</summary>
        private void HandleSync(JsonElement message)
        {
            switch (GetString(message, "action"))
            {
                case "tones":
                    if (message.TryGetProperty("at", out var at) && at.ValueKind == JsonValueKind.Array)
                    {
                        int n = 0;
                        foreach (var t in at.EnumerateArray())
                        {
                            if (n++ >= 16) break;
                            if (t.TryGetInt64(out long us)) _playerB?.ScheduleSyncTone(us);
                        }
                    }
                    string id = GetString(message, "id") ?? "";
                    long cal = Config.CalibrationUs;
                    Send(new { type = "sync", action = "ack", id = id.Length > 64 ? id[..64] : id, calUs = cal, extraUs = cal });
                    break;
                case "set":
                    long v = Math.Clamp(GetLong(message, "calUs", 0), 0, Protocol.MaxCalibrationUs);
                    Config.SaveCalibrationUs(v);
                    Console.WriteLine($"[싱크] 스피커 소리 맞추기: 이 PC를 {v / 1000.0:0.0}ms 늦춥니다");
                    break;
            }
        }

        private void HandleModeA(JsonElement message)
        {
            string action = GetString(message, "action") ?? "";
            if (action == "stop")
            {
                _senderA?.Dispose();
                _senderA = null;
                Send(new { type = "modeA", status = "ok" });
                return;
            }
            if (action != "start") return;
            if (GetInt(message, "codec", 0) != Protocol.CodecPcm16)
            {
                Send(new { type = "modeA", status = "error", message = "지원하지 않는 코덱입니다. PCM16만 지원합니다." });
                return;
            }

            bool tcp = GetString(message, "transport") == "tcp";
            int udpPort = GetInt(message, "udpPort", 48552);
            if (udpPort is < 1 or > 65535)
            {
                Send(new { type = "modeA", status = "error", message = "잘못된 오디오 포트입니다." });
                return;
            }

            _senderA?.Dispose();
            _senderA = null;
            ModeASender? sender = null;
            try
            {
                sender = new ModeASender(_phone, udpPort, tcp, _modeAPort);
                sender.Start();
                _senderA = sender;
                if (tcp) Send(new { type = "modeA", status = "ok", tcpPort = _modeAPort });
                else Send(new { type = "modeA", status = "ok" });
            }
            catch (Exception e)
            {
                sender?.Dispose();
                Send(new { type = "modeA", status = "error", message = e.Message });
            }
        }

        private void HandleModeB(JsonElement message)
        {
            string action = GetString(message, "action") ?? "";
            if (action == "stop")
            {
                _playerB?.Dispose();
                _playerB = null;
                Send(new { type = "modeB", status = "ok" });
                return;
            }
            if (action != "start") return;
            if (GetInt(message, "codec", 0) != Protocol.CodecPcm16)
            {
                Send(new { type = "modeB", status = "error", message = "지원하지 않는 코덱입니다. PCM16만 지원합니다." });
                return;
            }

            bool tcp = GetString(message, "transport") == "tcp";
            int delayMs = Protocol.NormalizePlayoutDelayMs(
                GetInt(message, "delayMs", Protocol.DefaultPlayoutDelayMs));
            _playerB?.Dispose();
            _playerB = null;
            ModeBPlayer? player = null;
            try
            {
                // Do not wait for the periodic clock thread when playback starts.
                Send(new { type = "clk", t0 = Clock.Us });
                player = new ModeBPlayer(_phone, _modeBPort, tcp, delayMs, () => _clock.OffsetUs);
                player.Start();
                _playerB = player;
                if (tcp) Send(new { type = "modeB", status = "ok", tcpPort = _modeBPort });
                else Send(new { type = "modeB", status = "ok", udpPort = _modeBPort });
            }
            catch (Exception e)
            {
                player?.Dispose();
                Send(new { type = "modeB", status = "error", message = e.Message });
            }
        }

        private void PingLoop()
        {
            while (!_closed)
            {
                Thread.Sleep(5_000);
                if (_closed) return;
                if (!_accepted && !_asking && Environment.TickCount64 - _openedMs > 10_000)
                {
                    Close(); // 인사나 증명 없이 붙어만 있는 접속
                    return;
                }
                Send(new { type = "ping" });
                if (Environment.TickCount64 - _lastPongMs > 15_000)
                {
                    Console.WriteLine("[연결] 휴대폰 응답이 없어 연결을 정리합니다.");
                    Close();
                    return;
                }
            }
        }

        /// <summary>재생 중이면 2초마다 "끊김 없이 쓸 수 있는 최소 공통 지연"을 소스에 보고한다 (자동 공통 지연).</summary>
        private void NeedLoop()
        {
            while (!_closed)
            {
                Thread.Sleep(2_000);
                if (_playerB?.NeedMs() is int need) Send(new { type = "need", ms = need });
            }
        }

        private void ClockLoop()
        {
            Thread.Sleep(200);
            while (!_closed)
            {
                if (_accepted) Send(new { type = "clk", t0 = Clock.Us });
                Thread.Sleep(_clock.NextTickDelayMs());
            }
        }

        private void Send(object value)
        {
            if (_closed) return;
            try
            {
                lock (_sendLock)
                {
                    _writer.WriteLine(JsonSerializer.Serialize(value));
                    _writer.Flush();
                }
            }
            catch
            {
                Close();
            }
        }

        public void Close()
        {
            if (_closed) return;
            _closed = true;
            try { _cancelled.Cancel(); } catch { }
            _senderA?.Dispose();
            _senderA = null;
            _playerB?.Dispose();
            _playerB = null;
            try { _client.Close(); } catch { }
            _server.OnClosed(this);
        }

        private static string? GetString(JsonElement message, string key) =>
            message.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.String
                ? value.GetString()
                : null;

        private static int GetInt(JsonElement message, string key, int fallback) =>
            message.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.Number
                ? value.GetInt32()
                : fallback;

        private static long GetLong(JsonElement message, string key, long fallback) =>
            message.TryGetProperty(key, out var value) && value.ValueKind == JsonValueKind.Number
                ? value.GetInt64()
                : fallback;
    }
}

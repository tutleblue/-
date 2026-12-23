using AudioBridge.Win;

// 화면과 소리 장치가 필요 없는 윈도우 코드의 시험 — 연결 허용(Pairing.cs)과 지연 바꾸기(DelaySchedule.cs, PlayoutScheduler.cs).
// 실행: dotnet run --project audiobridge/sim/pairing
int failed = 0;
void Check(string name, bool ok)
{
    Console.WriteLine($"[{(ok ? "OK  " : "FAIL")}] {name}");
    if (!ok) failed++;
}

string dir = Path.Combine(Path.GetTempPath(), "audiobridge-pairing-" + Guid.NewGuid().ToString("N"));
string path = Path.Combine(dir, "devices.json");
const string Phone = "11111111-2222-3333-4444-555555555555";
const string Other = "99999999-2222-3333-4444-555555555555";
try
{
    var store = new PairingStore(path);
    Check("처음 보는 기기는 모른다", !store.Knows(Phone) && !store.Verify(Phone, "n", PairingStore.Proof("", "n")));
    string token = store.Approve(Phone, "내 폰");
    Check("허용하면 기억한다", store.Knows(Phone) && store.Count == 1);
    Check("맞는 증명은 통과", store.Verify(Phone, "n1", PairingStore.Proof(token, "n1")));
    Check("다른 질문값의 증명을 다시 쓰면 거절", !store.Verify(Phone, "n2", PairingStore.Proof(token, "n1")));
    Check("다른 기기 ID로는 거절", !store.Verify(Other, "n1", PairingStore.Proof(token, "n1")));
    Check("빈 증명은 거절", !store.Verify(Phone, "n1", "") && !store.Verify(Phone, "n1", null));

    var again = new PairingStore(path);
    Check("다시 켜도 PC ID와 허용 목록이 유지된다", again.PcId == store.PcId && again.Verify(Phone, "n3", PairingStore.Proof(token, "n3")));
    string renewed = again.Approve(Phone, "내 폰");
    Check("다시 허용하면 옛 토큰은 무효", renewed != token && !again.Verify(Phone, "n4", PairingStore.Proof(token, "n4")));
    again.Clear();
    Check("모두 지우면 다시 물어본다", !new PairingStore(path).Knows(Phone));
    File.WriteAllText(path, "{깨진 파일");
    Check("파일이 깨지면 아무도 허용하지 않은 상태", new PairingStore(path).Count == 0);

    Check("이상한 기기 ID는 받지 않는다", !PairingStore.IsValidId("a") && !PairingStore.IsValidId("../../x-xxxxxx") && PairingStore.IsValidId(Phone));
    Check("안드로이드와 같은 HMAC 값", PairingStore.Proof("0123456789abcdef", "nonce-1") == "aec9dd9b32e650dcb3b13b97830239db0ab0eedd3fd3ad9b3a676e5526ab9b35");

    Check("같은 기기의 재접속은 자리를 넘겨받는다", SessionPolicy.MayReplace(Phone, "10.0.0.2", Phone, "10.0.0.9"));
    Check("다른 기기는 연결을 빼앗지 못한다", !SessionPolicy.MayReplace(Phone, "10.0.0.2", Other, "10.0.0.2"));
    Check("ID 없는 옛 앱이 ID 있는 연결을 빼앗지 못한다", !SessionPolicy.MayReplace(Phone, "10.0.0.2", null, "10.0.0.2"));
    Check("옛 앱끼리는 같은 주소일 때만", SessionPolicy.MayReplace(null, "10.0.0.2", null, "10.0.0.2") && !SessionPolicy.MayReplace(null, "10.0.0.2", null, "10.0.0.3"));
}
finally
{
    if (Directory.Exists(dir)) Directory.Delete(dir, true);
}

// sim/logic/LogicTest.kt의 "지연 바꾸기"와 같은 시험 — 두 판이 같은 결과를 내야 한다
Console.WriteLine("[지연 바꾸기]");
var s = new DelaySchedule(200);
s.Set(210, 1_000_000);
Check("정한 시각 전 소리는 옛 지연, 그 시각부터 새 지연", s.At(999_999) == 200 && s.At(1_000_000) == 210);
s.Set(230, 2_000_000);
Check("이어진 변경도 차례로", s.At(999_999) == 200 && s.At(1_999_999) == 210 && s.At(2_000_000) == 230);
s.Set(180, 1_500_000);
Check("더 이른 시각의 새 지시가 뒤의 옛 지시를 없앤다", s.At(1_499_999) == 210 && s.At(9_000_000) == 180);
s.Set(150, null);
Check("시각이 없으면 바로 (옛 소스)", s.At(0) == 150 && s.At(9_000_000) == 150);
for (int i = 0; i < 100; i++) s.Set(300 + i, 10_000_000L + i);
Check("변경이 많이 쌓여도 마지막 값이 맞다", s.At(20_000_000) == 399);

PlayoutScheduler LockedScheduler() { var p = new PlayoutScheduler(48000, 240); p.Decide(0, 240); return p; }
Check("10ms 늦추면 잡음과 상관없이 정확히 480샘플 무음", new long[] { -9_500, -10_000, -10_500 }.All(e =>
{
    var p = LockedScheduler();
    p.Step(10_000);
    return p.Decide(e, 240).Samples + p.Decide(e + 5_000, 240).Samples == 480 && p.Decide(0, 240).Kind == PlayoutScheduler.Kind.Play;
}));
var skipping = LockedScheduler();
skipping.Step(-7_000);
Check("7ms 당기면 정확히 336샘플 건너뜀", skipping.Decide(0, 240) == new PlayoutScheduler.Decision(PlayoutScheduler.Kind.Skip, 240) &&
    skipping.Decide(0, 240) == new PlayoutScheduler.Decision(PlayoutScheduler.Kind.Skip, 96) && skipping.Decide(0, 240).Kind == PlayoutScheduler.Kind.Play);
var fresh = new PlayoutScheduler(48000, 240);
fresh.Step(10_000);
Check("맞추기 전에는 맞추면서 반영한다", fresh.Decide(-2_000, 240) == new PlayoutScheduler.Decision(PlayoutScheduler.Kind.Silence, 96));

byte[] Pcm(int n) => Enumerable.Range(0, n * 4).Select(i => (byte)(i % 2 == 0 ? 0x10 : 0x27)).ToArray(); // 10,000
int Sample(byte[] b, int j) => (short)(b[j * 4] | b[j * 4 + 1] << 8);
var fader = new SwitchFader(2, 48000);
var fadedOut = Pcm(240);
fader.Apply(fadedOut, fadedOut.Length, true);
Check("끊기기 전 3ms를 줄여 0으로 끝낸다", Sample(fadedOut, 95) == 10_000 && Sample(fadedOut, 168) is >= 4_800 and <= 5_200 && Sample(fadedOut, 239) == 0);
fader.StartIn();
var first = Pcm(100); fader.Apply(first, first.Length, false);
var second = Pcm(100); fader.Apply(second, second.Length, false);
Check("끊긴 뒤 3ms는 조각이 나뉘어도 이어서 키운다", Sample(first, 0) == 0 && Sample(first, 72) is >= 4_800 and <= 5_200 &&
    Sample(second, 0) is >= 6_800 and <= 7_100 && Sample(second, 50) == 10_000);

Console.WriteLine(failed == 0 ? "전체 통과" : $"실패 {failed}개");
return failed == 0 ? 0 : 1;

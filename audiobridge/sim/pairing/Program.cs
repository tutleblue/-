using AudioBridge.Win;

// PC 연결 허용 로직 시험 — 실제 windows/Pairing.cs를 그대로 컴파일한다. 실행: dotnet run --project audiobridge/sim/pairing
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
Console.WriteLine(failed == 0 ? "전체 통과" : $"실패 {failed}개");
return failed == 0 ? 0 : 1;

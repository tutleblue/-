using NAudio.CoreAudioApi;
using NAudio.CoreAudioApi.Interfaces;

namespace AudioBridge.Win;

/// <summary>
/// 윈도우 기본 출력 장치가 바뀌었는지 알려 준다. 이미 열린 WASAPI 스트림은 기본 장치가 바뀌어도
/// 옛 장치에 남으므로, 쓰는 쪽이 <see cref="TakeChanged"/>를 보고 다시 열어야 한다.
/// </summary>
public sealed class OutputDeviceWatcher : IMMNotificationClient, IDisposable
{
    private MMDeviceEnumerator? _enumerator;
    private int _changed;

    public OutputDeviceWatcher()
    {
        try
        {
            _enumerator = new MMDeviceEnumerator();
            _enumerator.RegisterEndpointNotificationCallback(this);
        }
        catch
        {
            _enumerator = null; // 알림을 못 받아도 재생 중단 이벤트로는 다시 연다
        }
    }

    public bool Changed => Volatile.Read(ref _changed) != 0;

    /// <summary>마지막으로 확인한 뒤 바뀌었으면 true.</summary>
    public bool TakeChanged() => Interlocked.Exchange(ref _changed, 0) != 0;

    public void OnDefaultDeviceChanged(DataFlow flow, Role role, string defaultDeviceId)
    {
        // 재생은 Console, 루프백은 Multimedia 역할의 기본 장치를 쓴다. 윈도우는 둘을 함께 바꾼다.
        if (flow == DataFlow.Render && role != Role.Communications) Volatile.Write(ref _changed, 1);
    }

    public void OnDeviceStateChanged(string deviceId, DeviceState newState) { }
    public void OnDeviceAdded(string pwstrDeviceId) { }
    public void OnDeviceRemoved(string deviceId) { }
    public void OnPropertyValueChanged(string pwstrDeviceId, PropertyKey key) { }

    public void Dispose()
    {
        var enumerator = _enumerator;
        _enumerator = null;
        if (enumerator == null) return;
        try { enumerator.UnregisterEndpointNotificationCallback(this); } catch { }
        enumerator.Dispose();
    }
}

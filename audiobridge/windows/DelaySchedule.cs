namespace AudioBridge.Win;

/// <summary>
/// 공통 지연이 언제부터 얼마인지 — android/.../audio/DelaySchedule.kt와 같은 동작.
/// 소스가 정한 소스 시각에 녹음된 소리부터 새 지연을 써서 모든 스피커가 같은 소리에서 함께 바꾼다.
/// </summary>
public sealed class DelaySchedule
{
    private const int MaxPending = 16;
    private readonly record struct Change(long AtUs, int Ms);
    private readonly object _gate = new();
    private volatile Change[] _changes;

    public DelaySchedule(int ms) => _changes = [new Change(long.MinValue, ms)];

    /// <param name="atUs">null이면 바로 (적용 시각을 보내지 않는 옛 소스)</param>
    public void Set(int ms, long? atUs)
    {
        long at = atUs ?? long.MinValue;
        lock (_gate)
            _changes = [.. _changes.Where(c => c.AtUs < at).TakeLast(MaxPending - 1), new Change(at, ms)];
    }

    /// <summary>소스 시각 sourceUs에 녹음된 소리에 쓸 공통 지연 (ms)</summary>
    public int At(long sourceUs)
    {
        var changes = _changes;
        for (int i = changes.Length - 1; i > 0; i--)
            if (changes[i].AtUs <= sourceUs) return changes[i].Ms;
        return changes[0].Ms;
    }
}

/// <summary>지연이 바뀌어 소리가 끊기는 자리의 앞뒤 3ms를 줄였다 키워 '딱' 소리를 막는다 (16bit LE PCM).</summary>
public sealed class SwitchFader(int channels, int sampleRate)
{
    private const int FadeMs = 3;
    private readonly int _length = sampleRate * FadeMs / 1000;
    private int _inLeft;

    /// <summary>다음에 쓰는 소리부터 서서히 키운다</summary>
    public void StartIn() => _inLeft = _length;

    /// <param name="fadeOut">이 조각 바로 뒤에서 지연이 바뀐다</param>
    public void Apply(byte[] pcm, int bytes, bool fadeOut)
    {
        if (!fadeOut && _inLeft == 0) return;
        int n = bytes / (2 * channels);
        for (int j = 0; j < n; j++)
        {
            float gain = 1f;
            if (_inLeft > 0) gain = 1f - _inLeft-- / (float)_length;
            int left = n - 1 - j;
            if (fadeOut && left < _length) gain *= left / (float)_length;
            if (gain == 1f) continue;
            for (int c = 0; c < channels; c++)
            {
                int i = (j * channels + c) * 2;
                int v = (int)((short)(pcm[i] | pcm[i + 1] << 8) * gain);
                pcm[i] = (byte)v;
                pcm[i + 1] = (byte)(v >> 8);
            }
        }
    }
}

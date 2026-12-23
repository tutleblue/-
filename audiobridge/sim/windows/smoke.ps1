# 윈도우 앱을 실제로 띄우고 가짜 폰으로 접속해 연결 허용 절차(PROTOCOL.md §2.1)를 처음부터 끝까지 확인한다.
# CI의 윈도우 가상 PC용이다. 창을 띄우고 화면을 찍으므로 쓰고 있는 PC에서는 돌리지 않는다.
# 사용법: pwsh smoke.ps1 -Exe AudioBridgeWin.exe -Out 결과폴더
param([Parameter(Mandatory)][string]$Exe, [Parameter(Mandatory)][string]$Out, [int]$Port = 48650)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms, System.Drawing
New-Item -ItemType Directory -Force $Out | Out-Null
$script:failed = 0
$utf8 = [Text.UTF8Encoding]::new($false)

function Test-That([string]$What, [bool]$Ok) {
    if ($Ok) { Write-Host "[OK  ] $What" } else { Write-Host "[FAIL] $What"; $script:failed++ }
}
function Start-App {
    $p = Start-Process $Exe -ArgumentList "--ctl-port=$Port" -PassThru
    foreach ($i in 1..60) {
        if ($p.HasExited) { throw "앱이 바로 꺼졌다 (종료 코드 $($p.ExitCode))" }
        try { $t = [Net.Sockets.TcpClient]::new('127.0.0.1', $Port); $t.Close(); return $p } catch { Start-Sleep -Milliseconds 500 }
    }
    throw '앱이 30초 안에 연결을 받지 않는다'
}
function Send-Msg($Phone, [hashtable]$Message) {
    $bytes = $utf8.GetBytes(($Message | ConvertTo-Json -Compress) + "`n")
    $Phone.Stream.Write($bytes, 0, $bytes.Length)
}
function Connect-Phone([string]$Name, [string]$Id) {
    $c = [Net.Sockets.TcpClient]::new('127.0.0.1', $Port)
    $phone = @{ Client = $c; Stream = $c.GetStream(); Text = ''; Closed = $false }
    Send-Msg $phone @{ type = 'hello'; name = $Name; version = 1; kind = 'phone'; deviceId = $Id }
    $phone
}
# 원하는 종류의 다음 메시지. 시간 안에 없으면 $null
function Wait-Msg($Phone, [string[]]$Types, [int]$Ms = 5000) {
    $until = [Environment]::TickCount64 + $Ms
    $buffer = [byte[]]::new(4096)
    while ($true) {
        while (($n = $Phone.Text.IndexOf("`n")) -ge 0) {
            $line = $Phone.Text.Substring(0, $n); $Phone.Text = $Phone.Text.Substring($n + 1)
            $m = $line | ConvertFrom-Json
            if ($Types -contains $m.type) { return $m }
        }
        if ([Environment]::TickCount64 -gt $until -or $Phone.Closed) { return $null }
        try {
            if ($Phone.Client.Client.Poll(50000, [Net.Sockets.SelectMode]::SelectRead)) {
                $read = $Phone.Stream.Read($buffer, 0, $buffer.Length)
                if ($read -eq 0) { $Phone.Closed = $true } else { $Phone.Text += $utf8.GetString($buffer, 0, $read) }
            }
        } catch { $Phone.Closed = $true }
    }
}
function Get-Proof([string]$Token, [string]$Nonce) {
    $h = [Security.Cryptography.HMACSHA256]::new($utf8.GetBytes($Token))
    [Convert]::ToHexString($h.ComputeHash($utf8.GetBytes($Nonce))).ToLowerInvariant()
}
function Find-Button($App, [string]$Text) {
    $A = [Windows.Automation.AutomationElement]
    $mine = [Windows.Automation.PropertyCondition]::new($A::ProcessIdProperty, $App.Id)
    $window = $A::RootElement.FindFirst([Windows.Automation.TreeScope]::Children, $mine)
    if (-not $window) { return $null }
    $window.FindFirst([Windows.Automation.TreeScope]::Descendants, [Windows.Automation.AndCondition]::new(
        [Windows.Automation.PropertyCondition]::new($A::NameProperty, $Text),
        [Windows.Automation.PropertyCondition]::new($A::ControlTypeProperty, [Windows.Automation.ControlType]::Button)))
}
function Push-Button($App, [string]$Text) {
    foreach ($i in 1..30) {
        $b = Find-Button $App $Text
        if ($b) { $b.GetCurrentPattern([Windows.Automation.InvokePattern]::Pattern).Invoke(); return $true }
        Start-Sleep -Milliseconds 200
    }
    $false
}
function Save-Screen([string]$Name) {
    $r = [Windows.Forms.Screen]::PrimaryScreen.Bounds
    $b = [Drawing.Bitmap]::new($r.Width, $r.Height)
    [Drawing.Graphics]::FromImage($b).CopyFromScreen($r.Location, [Drawing.Point]::Empty, $r.Size)
    $b.Save((Join-Path $Out "$Name.png"))
}

$idA = 'aaaaaaaa-0000-0000-0000-000000000001'
$idB = 'bbbbbbbb-0000-0000-0000-000000000002'
$app = Start-App
try {
    Write-Host '[처음 보는 폰]'
    $a = Connect-Phone '시험용 폰' $idA
    $m = Wait-Msg $a @('pair', 'hello', 'error')
    Test-That 'PC가 바로 받지 않고 기다리라고 한다' ($m.type -eq 'pair' -and $m.action -eq 'wait')
    Send-Msg $a @{ type = 'modeA'; action = 'start'; udpPort = 48699; transport = 'udp' }
    Test-That '허용하기 전의 소리 요청은 무시한다' ($null -eq (Wait-Msg $a @('modeA', 'hello', 'clk') 2000))
    Save-Screen '1-approval-card'
    Test-That "화면의 '허용'을 누를 수 있다" (Push-Button $app '허용')
    $grant = Wait-Msg $a @('pair')
    Test-That '토큰을 준다' ($grant.action -eq 'grant' -and $grant.token.Length -eq 64)
    Test-That '이어서 연결을 받아들인다' ((Wait-Msg $a @('hello')).kind -eq 'pc')
    Start-Sleep -Milliseconds 500
    Test-That '허용 카드가 사라진다' ($null -eq (Find-Button $app '허용'))
    Save-Screen '2-connected'
    Send-Msg $a @{ type = 'modeA'; action = 'start'; udpPort = 48699; transport = 'udp' }
    $m = Wait-Msg $a @('modeA') 10000
    Test-That "허용한 뒤의 소리 요청에는 답한다 (이 PC의 답: $($m.status) $($m.message))" ($null -ne $m)
    Send-Msg $a @{ type = 'modeA'; action = 'stop' }

    Write-Host '[다른 폰이 끼어들 때]'
    $b = Connect-Phone '다른 폰' $idB
    Test-That '사용 중이라고 거절한다' ((Wait-Msg $b @('pair', 'hello', 'error')).code -eq 'busy')
    Send-Msg $a @{ type = 'ping' }
    Test-That '쓰던 연결은 그대로다' ($null -ne (Wait-Msg $a @('pong')))

    Write-Host '[허용한 폰이 다시 붙을 때]'
    $a2 = Connect-Phone '시험용 폰' $idA
    $m = Wait-Msg $a2 @('pair', 'hello', 'error')
    Test-That '토큰을 가졌는지 묻는다' ($m.action -eq 'challenge')
    Send-Msg $a2 @{ type = 'pair'; action = 'proof'; proof = (Get-Proof $grant.token $m.nonce) }
    Test-That '묻지 않고 연결된다' ((Wait-Msg $a2 @('hello', 'pair', 'error')).type -eq 'hello')
    $null = Wait-Msg $a @('none') 2000
    Test-That '옛 연결은 정리된다' $a.Closed

    Write-Host '[식별자만 흉내 낸 기기]'
    $fake = Connect-Phone '흉내' $idA
    $m = Wait-Msg $fake @('pair', 'hello', 'error')
    Send-Msg $fake @{ type = 'pair'; action = 'proof'; proof = (Get-Proof ('0' * 64) $m.nonce) }
    Test-That '증명이 틀리면 화면에서 다시 묻는다' ((Wait-Msg $fake @('hello', 'pair', 'error')).action -eq 'wait')
    Test-That "화면의 '거절'을 누를 수 있다" (Push-Button $app '거절')
    Test-That '거절을 알린다' ((Wait-Msg $fake @('hello', 'pair', 'error')).code -eq 'denied')
    Send-Msg $a2 @{ type = 'ping' }
    Test-That '진짜 폰의 연결은 그대로다' ($null -ne (Wait-Msg $a2 @('pong')))
    $a2.Client.Close()
    Start-Sleep -Seconds 1
    $b2 = Connect-Phone '다른 폰' $idB
    Test-That '거절한 주소는 1분 동안 다시 묻지 않는다' ((Wait-Msg $b2 @('pair', 'hello', 'error')).code -eq 'denied')

    Write-Host '[앱을 껐다 켠 뒤]'
    Test-That '여기까지 앱이 살아 있다' (-not $app.HasExited)
    Stop-Process $app -Force; $app.WaitForExit()
    $app = Start-App
    $a3 = Connect-Phone '시험용 폰' $idA
    $m = Wait-Msg $a3 @('pair', 'hello', 'error')
    Send-Msg $a3 @{ type = 'pair'; action = 'proof'; proof = (Get-Proof $grant.token $m.nonce) }
    Test-That '허용한 기기를 기억한다' ((Wait-Msg $a3 @('hello', 'pair', 'error')).type -eq 'hello')
} catch {
    Write-Host "[FAIL] $_`n$($_.ScriptStackTrace)"; $script:failed++
    try { Save-Screen 'error' } catch { }
} finally {
    if (-not $app.HasExited) { Stop-Process $app -Force }
}
if ($script:failed) { Write-Host "실패 $($script:failed)건"; exit 1 }
Write-Host '전체 통과'

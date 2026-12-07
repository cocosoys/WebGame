param(
    [Parameter(Mandatory = $true)] [string]$HostIp,
    [int]$AgentPort = 8090,
    [int]$StreamPort = 8080,
    [Parameter(Mandatory = $true)] [string]$CloudKey,
    [string]$WebGameBase = "https://192.168.59.129:25574",
    [string]$ClientId = "",
    [string]$Player = "CloudCheck",
    [int]$BrowserTimeoutSec = 180,
    [switch]$Browser,
    [switch]$StartSession
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$NodeModules = Join-Path $RepoRoot "web\node_modules"
$LiveScript = Join-Path $PSScriptRoot "Test-LiveVideo.js"

function Invoke-Json([string]$url, [string]$method = "GET", [string]$body = "", [int]$timeoutSec = 8) {
    $curlArgs = @("-k", "-sS", "--max-time", "$timeoutSec", "-X", $method)
    $bodyFile = $null
    if ($body) {
        $bodyFile = [System.IO.Path]::GetTempFileName()
        [System.IO.File]::WriteAllText($bodyFile, $body, (New-Object System.Text.UTF8Encoding($false)))
        $curlArgs += @("-H", "Content-Type: application/json", "--data-binary", "@$bodyFile")
    }
    $curlArgs += $url
    try {
        $raw = & curl.exe @curlArgs
        if ($LASTEXITCODE -ne 0) {
            throw "curl failed ($LASTEXITCODE): $url -> $raw"
        }
        if (-not $raw) {
            throw "empty response: $url"
        }
        return $raw | ConvertFrom-Json
    } finally {
        if ($bodyFile) { Remove-Item -LiteralPath $bodyFile -Force -ErrorAction SilentlyContinue }
    }
}
$Report = [ordered]@{
    host = $HostIp
    agent = $false
    agentHealth = $null
    stream = $false
    streamHealth = $null
    session = $false
    sessionId = ""
    playUrl = ""
    video = $false
    videoState = $null
    checks = @()
}

function Add-Check([string]$name, [bool]$ok, [string]$detail) {
    $Report.checks += [ordered]@{ name = $name; ok = $ok; detail = $detail }
    $tag = if ($ok) { "PASS" } else { "FAIL" }
    Write-Output ("[{0}] {1}: {2}" -f $tag, $name, $detail)
}

function Test-Tcp([string]$hostName, [int]$port, [int]$timeoutMs = 2000) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $iar = $client.BeginConnect($hostName, $port, $null, $null)
        if (-not $iar.AsyncWaitHandle.WaitOne($timeoutMs, $false)) { return $false }
        $client.EndConnect($iar)
        return $true
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

try {
    Add-Check "tcp-agent-$AgentPort" (Test-Tcp $HostIp $AgentPort) "$HostIp`:$AgentPort"
    Add-Check "tcp-stream-$StreamPort" (Test-Tcp $HostIp $StreamPort) "$HostIp`:$StreamPort"

    $agentUri = "http://$HostIp`:$AgentPort/health"
    try {
        $agent = Invoke-RestMethod -Uri $agentUri -Headers @{ "X-Cloud-Key" = $CloudKey } -TimeoutSec 8
        $Report.agentHealth = $agent
        $Report.agent = [bool]$agent.ok
        Add-Check "agent-health" $Report.agent ("ok={0} streamBase={1} game={2}" -f $agent.ok, $agent.streamBase, $agent.game.state)
    } catch {
        Add-Check "agent-health" $false $_.Exception.Message
    }

    $streamUri = "https://$HostIp`:$StreamPort/api/v1/health?token=$([uri]::EscapeDataString($CloudKey))"
    try {
        $stream = Invoke-Json $streamUri "GET" "" 8
        $Report.streamHealth = $stream
        $Report.stream = [bool]$stream.ok
        Add-Check "stream-health" $Report.stream ("ok={0}" -f $stream.ok)
    } catch {
        Add-Check "stream-health" $false $_.Exception.Message
    }

    if ($StartSession) {
        if ([string]::IsNullOrWhiteSpace($ClientId)) {
            Add-Check "session-start" $false "StartSession requires -ClientId"
        } else {
            $body = @{ clientId = $ClientId; player = $Player; token = $CloudKey } | ConvertTo-Json -Compress
            try {
                $start = Invoke-Json "$WebGameBase/api/plugins/WebGame/cloud/session/start" "POST" $body 180
                if ($start.code -ne 200 -or -not $start.data.sessionId) {
                    Add-Check "session-start" $false ("code={0} msg={1}" -f $start.code, $start.msg)
                } else {
                    $Report.session = $true
                    $Report.sessionId = [string]$start.data.sessionId
                    $play = [string]$start.data.playUrl
                    if ($play.StartsWith("/")) { $play = $WebGameBase.TrimEnd("/") + $play }
                    $Report.playUrl = $play
                    Add-Check "session-start" $true ("session={0} playUrl={1}" -f $Report.sessionId, $play)
                }
            } catch {
                Add-Check "session-start" $false $_.Exception.Message
            }
        }
    }

    if ($Browser) {
        if (-not $Report.playUrl) {
            Add-Check "browser-video" $false "no playUrl; use -StartSession -ClientId or open a session manually"
        } elseif (-not (Test-Path $LiveScript)) {
            Add-Check "browser-video" $false "missing $LiveScript"
        } else {
            $env:NODE_PATH = $NodeModules
            $oldBrowser = $env:CLOUD_TEST_BROWSER
            if (-not $oldBrowser) {
                $edge = "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
                if (Test-Path $edge) { $env:CLOUD_TEST_BROWSER = $edge }
            }
            & node $LiveScript $Report.playUrl $BrowserTimeoutSec 2>&1 | Tee-Object -Variable browserOut | Out-Host
            $videoOk = ($LASTEXITCODE -eq 0)
            $Report.video = $videoOk
            $jsonLine = $browserOut | Where-Object { $_.ToString().Trim().StartsWith("{") } | Select-Object -Last 1
            if ($jsonLine) {
                try { $Report.videoState = $jsonLine | ConvertFrom-Json } catch { }
            }
            Add-Check "browser-video" $videoOk ("readyState/width/height from Test-LiveVideo.js")
            $env:CLOUD_TEST_BROWSER = $oldBrowser
        }
    }

    if ($Report.sessionId) {
        try {
            $endBody = @{ sessionId = $Report.sessionId } | ConvertTo-Json -Compress
            Invoke-Json "$WebGameBase/api/plugins/WebGame/cloud/session/end" "POST" $endBody 20 | Out-Null
            Add-Check "session-end" $true $Report.sessionId
        } catch {
            Add-Check "session-end" $false $_.Exception.Message
        }
    }

    Write-Output ($Report | ConvertTo-Json -Depth 8)
    $allMandatory = $Report.agent -and $Report.stream
    if ($StartSession) { $allMandatory = $allMandatory -and $Report.session }
    if ($Browser) { $allMandatory = $allMandatory -and $Report.video }
    if (-not $allMandatory) { exit 2 }
    exit 0
} catch {
    Write-Error $_
    Write-Output ($Report | ConvertTo-Json -Depth 8)
    exit 1
}

param(
    [string]$Root = "",
    [string]$Account = "",
    [switch]$SkipFirewall,
    [switch]$SkipTask
)

$ErrorActionPreference = "Stop"

function Say([string]$Text, [string]$Color = "Gray") { Write-Host $Text -ForegroundColor $Color }
function Ok([string]$Text)   { Say "[ok] $Text" "Green" }
function Note([string]$Text) { Say "[i]  $Text" "Cyan" }
function Fail([string]$Text) { Say "[fail] $Text" "Red"; exit 1 }

if ([string]::IsNullOrWhiteSpace($Root)) {
    $proc = Get-Process stream-server -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($proc -and $proc.Path) {
        $Root = Split-Path -Parent $proc.Path
    } else {
        $Root = "C:\Program Files\cloud-stream"
    }
}
if (-not (Test-Path (Join-Path $Root "stream-server.exe"))) {
    Fail "invalid root: $Root does not contain stream-server.exe; pass -Root explicitly"
}
Ok "root: $Root"

$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) { Fail "run this from an elevated PowerShell window" }

$here = $PSScriptRoot
if (-not $here) { $here = Split-Path -Parent $MyInvocation.MyCommand.Path }
$srcExe = Join-Path $here "cloud-session-agent.exe"
$srcCs  = Join-Path $here "cloud-session-agent.cs"
if (-not (Test-Path $srcExe)) { Fail "missing file: cloud-session-agent.exe" }
if (-not (Test-Path $srcCs))  { Fail "missing file: cloud-session-agent.cs" }

$agentDir = Join-Path $Root "tools\agent"
New-Item -ItemType Directory -Force -Path $agentDir | Out-Null
Copy-Item -LiteralPath $srcExe -Destination (Join-Path $agentDir "cloud-session-agent.exe") -Force
Copy-Item -LiteralPath $srcCs  -Destination (Join-Path $Root "tools\cloud-session-agent.cs") -Force
Ok "agent binary installed at tools\agent"

$gameDirs = @(
    "games\saves",
    "games\instances",
    "games\clients\1.12.2-Forge_14.23.5.2864\mods"
)
foreach ($d in $gameDirs) {
    New-Item -ItemType Directory -Force -Path (Join-Path $Root $d) | Out-Null
}
Ok "game directories ensured"

$configPath = Join-Path $Root "config.toml"
if (-not (Test-Path $configPath)) { $configPath = Join-Path $Root "stream-config.toml" }
if (-not (Test-Path $configPath)) { Fail "config.toml / stream-config.toml not found" }
Ok "agent config: $configPath"

if ([string]::IsNullOrWhiteSpace($Account)) {
    $Account = [Security.Principal.WindowsIdentity]::GetCurrent().Name
}
Ok "task account: $Account"

if (-not $SkipFirewall) {
    Note "creating TCP 8090 firewall rule"
    netsh advfirewall firewall delete rule name="cloud-stream agent 8090" *> $null
    netsh advfirewall firewall add rule name="cloud-stream agent 8090" dir=in action=allow protocol=TCP localport=8090 profile=any *> $null
    if ($LASTEXITCODE -ne 0) { Fail "failed to create 8090 firewall rule" }
    Ok "8090 firewall rule created"
}

Note "creating 8090 URL ACL"
netsh http delete urlacl url=http://+:8090/ *> $null
netsh http add urlacl url=http://+:8090/ user="$Account" *> $null
if ($LASTEXITCODE -ne 0) { Fail "failed to create 8090 URL ACL for $Account" }
Ok "8090 URL ACL created"

if (-not $SkipTask) {
    Note "registering MCStreamAgent scheduled task"
    $boundary = (Get-Date).ToString("yyyy-MM-ddTHH:mm:ss")
    $xmlPath = Join-Path $env:TEMP "MCStreamAgent.xml"
    $exeXml     = [System.Security.SecurityElement]::Escape((Join-Path $agentDir "cloud-session-agent.exe"))
    $rootXml    = [System.Security.SecurityElement]::Escape($Root)
    $accountXml = [System.Security.SecurityElement]::Escape($Account)
    $argsXml    = [System.Security.SecurityElement]::Escape("--config=`"$configPath`"")

    $xml = @"
<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>cloud-stream session agent on port 8090</Description>
  </RegistrationInfo>
  <Triggers>
    <LogonTrigger>
      <Enabled>true</Enabled>
      <UserId>$accountXml</UserId>
    </LogonTrigger>
    <TimeTrigger>
      <StartBoundary>$boundary</StartBoundary>
      <Enabled>true</Enabled>
      <Repetition>
        <Interval>PT1M</Interval>
        <StopAtDurationEnd>false</StopAtDurationEnd>
      </Repetition>
    </TimeTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <UserId>$accountXml</UserId>
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <AllowHardTerminate>true</AllowHardTerminate>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <StartWhenAvailable>true</StartWhenAvailable>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <Enabled>true</Enabled>
    <Hidden>false</Hidden>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>$exeXml</Command>
      <Arguments>$argsXml</Arguments>
      <WorkingDirectory>$rootXml</WorkingDirectory>
    </Exec>
  </Actions>
</Task>
"@

    Set-Content -LiteralPath $xmlPath -Value $xml -Encoding Unicode
    schtasks /Create /TN "MCStreamAgent" /XML "$xmlPath" /F | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Remove-Item -LiteralPath $xmlPath -Force -ErrorAction SilentlyContinue
        Fail "failed to register MCStreamAgent task"
    }
    Remove-Item -LiteralPath $xmlPath -Force -ErrorAction SilentlyContinue
    schtasks /Run /TN "MCStreamAgent" | Out-Null
    Ok "MCStreamAgent registered and started"
}

Note "waiting for 8090"
Start-Sleep -Seconds 2
$token = ""
foreach ($pat in @('^\s*auth_token\s*=\s*"([^"]*)"', "^\s*auth_token\s*=\s*'([^']*)'")) {
    $m = Select-String -LiteralPath $configPath -Pattern $pat -AllMatches | Select-Object -First 1
    if ($m) { $token = $m.Matches[0].Groups[1].Value; break }
}

$connected = $false
for ($i = 0; $i -lt 5; $i++) {
    try {
        $tcp = New-Object Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect("127.0.0.1", 8090, $null, $null)
        if ($ar.AsyncWaitHandle.WaitOne(1000)) {
            $tcp.EndConnect($ar)
            $connected = $true
            $tcp.Close()
            break
        }
        $tcp.Close()
    } catch { }
    Start-Sleep -Seconds 1
}

if (-not $connected) { Fail "8090 is not listening; check $Root\logs\agent.log" }
Ok "127.0.0.1:8090 is listening"

if ($token) {
    try {
        $h = Invoke-RestMethod "http://127.0.0.1:8090/health" -Headers @{ Authorization = "Bearer $token" } -TimeoutSec 5
        Ok ("agent health: " + ($h | ConvertTo-Json -Compress -Depth 3))
    } catch {
        Say "[warn] 8090 is listening but /health failed: $($_.Exception.Message)" "Yellow"
    }
} else {
    Say "[warn] auth_token not found in config; skipped /health" "Yellow"
}

Say ""
Ok "done: from .129 test Test-NetConnection 192.168.59.130 -Port 8090"

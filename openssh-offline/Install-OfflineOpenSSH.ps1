param(
    [string]$ClientAddress = "192.168.59.129",
    [string]$Account = ""
)

$ErrorActionPreference = "Stop"

function Say([string]$Text, [string]$Color = "Gray") { Write-Host $Text -ForegroundColor $Color }
function Ok([string]$Text)   { Say "[ok] $Text" "Green" }
function Note([string]$Text) { Say "[i]  $Text" "Cyan" }
function Fail([string]$Text) { Say "[fail] $Text" "Red"; exit 1 }

$here = $PSScriptRoot
if (-not $here) { $here = Split-Path -Parent $MyInvocation.MyCommand.Path }

$zip = Join-Path $here "OpenSSH-Win64.zip"
$pub = Join-Path $here "authorized_key.pub"
if (-not (Test-Path $zip)) { Fail "missing OpenSSH-Win64.zip" }
if (-not (Test-Path $pub)) { Fail "missing authorized_key.pub" }

$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) { Fail "run this from an elevated PowerShell window" }

if ([string]::IsNullOrWhiteSpace($Account)) {
    $who = (whoami).Trim()
    $Account = ($who -split '\\')[-1]
}
Note "SSH account: $Account"
Note "Allowed source: $ClientAddress"

$installDir = "C:\Program Files\OpenSSH"
$sshDir = Join-Path $env:ProgramData "ssh"
$configPath = Join-Path $sshDir "sshd_config"

# 1. Extract and copy OpenSSH
$temp = Join-Path $env:TEMP ("openssh-offline-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $temp | Out-Null
try {
    Expand-Archive -LiteralPath $zip -DestinationPath $temp -Force
    $src = Join-Path $temp "OpenSSH-Win64"
    if (-not (Test-Path (Join-Path $src "sshd.exe"))) { Fail "bad zip layout: OpenSSH-Win64\sshd.exe not found" }

    New-Item -ItemType Directory -Force -Path $installDir | Out-Null
    Copy-Item -Path (Join-Path $src "*") -Destination $installDir -Recurse -Force
    Ok "OpenSSH copied to $installDir"
} finally {
    Remove-Item -LiteralPath $temp -Recurse -Force -ErrorAction SilentlyContinue
}

# 2. Remove old service if present
if (Get-Service sshd -ErrorAction SilentlyContinue) {
    Note "existing sshd service found; stopping and deleting it"
    Stop-Service sshd -Force -ErrorAction SilentlyContinue
    sc.exe delete sshd | Out-Null
    Start-Sleep -Seconds 2
}

# 3. Generate host keys
New-Item -ItemType Directory -Force -Path $sshDir | Out-Null
& (Join-Path $installDir "ssh-keygen.exe") -A | Out-Null
if (-not (Test-Path (Join-Path $sshDir "ssh_host_ed25519_key"))) {
    Fail "host key not generated: $sshDir\ssh_host_ed25519_key"
}
Ok "host keys generated"

# 4. sshd_config
if (Test-Path $configPath) {
    $bak = "$configPath.bak-" + (Get-Date -Format "yyyyMMdd-HHmmss")
    Copy-Item -LiteralPath $configPath -Destination $bak -Force
    Note "old config backed up to $bak"
}
Copy-Item -LiteralPath (Join-Path $installDir "sshd_config_default") -Destination $configPath -Force
$content = Get-Content -LiteralPath $configPath -Raw
$content = $content -replace '(?m)^#PasswordAuthentication yes', 'PasswordAuthentication no'
$content = $content -replace '(?m)^#PubkeyAuthentication yes', 'PubkeyAuthentication yes'
$content = $content -replace '(?m)^Subsystem\s+sftp\s+sftp-server\.exe', ("Subsystem sftp " + (Join-Path $installDir 'sftp-server.exe'))
if ($content -notmatch '(?m)^PasswordAuthentication\s+no') {
    $content = "PasswordAuthentication no`r`n" + $content
}
if ($content -notmatch '(?m)^PubkeyAuthentication\s+yes') {
    $content = "PubkeyAuthentication yes`r`n" + $content
}
Set-Content -LiteralPath $configPath -Value $content -Encoding ASCII
Ok "sshd_config written"

# 5. Install the public key for both administrator and user lookup paths
$keyLine = (Get-Content -LiteralPath $pub -Raw).Trim()
if ($keyLine -notmatch '^ssh-(ed25519|rsa)\s+AAAA') { Fail "authorized_key.pub is not a valid OpenSSH public key" }

$adminKeys = Join-Path $sshDir "administrators_authorized_keys"
Set-Content -LiteralPath $adminKeys -Value ($keyLine + "`r`n") -Encoding ASCII
icacls $adminKeys /inheritance:r /grant:r "*S-1-5-18:F" "*S-1-5-32-544:F" | Out-Null
Ok "admin key written: $adminKeys"

$userDir = Join-Path $env:SystemDrive "Users\$Account\.ssh"
New-Item -ItemType Directory -Force -Path $userDir | Out-Null
$userKeys = Join-Path $userDir "authorized_keys"
Set-Content -LiteralPath $userKeys -Value ($keyLine + "`r`n") -Encoding ASCII
icacls $userKeys /inheritance:r /grant:r "$Account:F" "*S-1-5-18:F" | Out-Null
Ok "user key written: $userKeys"

# 6. Firewall: only the build host and loopback
netsh advfirewall firewall delete rule name="OpenSSH SSH Server (sshd)" *> $null
netsh advfirewall firewall delete rule name="cloud-stream ssh 22" *> $null
netsh advfirewall firewall add rule name="cloud-stream ssh 22" dir=in action=allow protocol=TCP localport=22 remoteip="$ClientAddress,127.0.0.1" profile=any *> $null
if ($LASTEXITCODE -ne 0) { Fail "failed to create the TCP 22 firewall rule" }
Ok "TCP 22 firewall rule created"

# 7. Register and start sshd
New-Service -Name sshd -BinaryPathName "`"$installDir\sshd.exe`"" -StartupType Automatic -DisplayName "OpenSSH SSH Server" -Description "OpenSSH SSH Server" | Out-Null
sc.exe privs sshd SeAssignPrimaryTokenPrivilege/SeTcbPrivilege/SeBackupPrivilege/SeRestorePrivilege/SeImpersonatePrivilege | Out-Null
& (Join-Path $installDir "sshd.exe") -t
if ($LASTEXITCODE -ne 0) { Fail "sshd -t config check failed" }
Set-Service sshd -StartupType Automatic
Start-Service sshd
Start-Sleep -Seconds 2
if ((Get-Service sshd).Status -ne "Running") { Fail "sshd did not start; check C:\ProgramData\ssh\logs\sshd.log" }
Ok "sshd is running"

# 8. Port check
try {
    $tcp = New-Object Net.Sockets.TcpClient
    $ar = $tcp.BeginConnect("127.0.0.1", 22, $null, $null)
    if (-not $ar.AsyncWaitHandle.WaitOne(3000)) { Fail "port 22 is not listening" }
    $tcp.EndConnect($ar)
    $tcp.Close()
    Ok "127.0.0.1:22 is listening"
} catch {
    Fail "port 22 connection failed: $($_.Exception.Message)"
}

Say ""
Ok ("Done. From .129 test: ssh -i C:\Users\user\.ssh\id_ed25519_mc {0}@192.168.59.130" -f $Account)

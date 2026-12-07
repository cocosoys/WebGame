$ErrorActionPreference = "Continue"
$key = "wHUTup98pWezQyJjAhPZquutLGubdWAu"
$url = "https://127.0.0.1:8080/api/v1/health?token=" + [uri]::EscapeDataString($key)

"DefaultWebProxy: " + [System.Net.WebRequest]::DefaultWebProxy
try {
    $p = [System.Net.WebRequest]::DefaultWebProxy.GetProxy([uri]$url)
    "ProxyForUrl: " + $p.AbsoluteUri
} catch { "ProxyErr: $($_.Exception.Message)" }

"TLS protocols before: " + [Net.ServicePointManager]::SecurityProtocol

function TryWebClient([bool]$noProxy, [bool]$trustAll) {
    try {
        if ($trustAll) {
            [Net.ServicePointManager]::ServerCertificateValidationCallback = { $true }
        }
        if ($noProxy) {
            [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        }
        $wc = New-Object Net.WebClient
        if ($noProxy) { $wc.Proxy = $null }
        $wc.Headers["Authorization"] = "Bearer " + $key
        $raw = $wc.DownloadString($url)
        "OK noProxy=$noProxy trustAll=$trustAll len=$($raw.Length) head=$($raw.Substring(0, [Math]::Min(60, $raw.Length)))"
    } catch {
        "ERR noProxy=$noProxy trustAll=$trustAll : $($_.Exception.Message)"
        "INNER: $($_.Exception.InnerException.Message)"
    }
}

TryWebClient $false $false
TryWebClient $true $false
TryWebClient $true $true
TryWebClient $false $true

"curl:"
curl.exe -k -s $url

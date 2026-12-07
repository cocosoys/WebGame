$p = 'C:\Program Files\cloud-stream\stream-config.toml'
$raw = [IO.File]::ReadAllText($p)
$new = [regex]::Replace($raw, '(?m)^(#[^\r\n]*?)(tls_cert\s*=)', "`$1`r`n tls_cert =", 1)
if ($new -eq $raw) { "no merged tls_cert line found"; exit 1 }
[IO.File]::WriteAllText($p, $new, (New-Object Text.UTF8Encoding($false)))
"fixed"
Select-String -LiteralPath $p -Pattern 'tls_cert|tls_key' | ForEach-Object { $_.Line }

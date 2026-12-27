# One-time owner setup. Run from the repository; no secrets are committed or printed.
$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest
Set-Location $PSScriptRoot
if (!(Get-Command node -ErrorAction SilentlyContinue) -or !(Get-Command npx -ErrorAction SilentlyContinue)) {
    throw "Node.js and npx are required."
}
$public = ""
if (Get-Command gh -ErrorAction SilentlyContinue) {
    $publicOut = & gh variable get ARIA_MB_INDEX_PUBLIC_KEY_BASE64 --repo jssantogit/Aria 2>$null
    if ($LASTEXITCODE -eq 0 -and $null -ne $publicOut) { $public = ($publicOut -join "").Trim() }
}
if (!$public) {
    $public = Read-Host "Public key ARIA_MB_INDEX_PUBLIC_KEY_BASE64 (GitHub Actions variable, not a secret)"
}
if ($public -notmatch '^[A-Za-z0-9+/]+={0,2}$') { throw "Invalid public key format." }
$user = Read-Host "Choose the Aria Index username (not your GitHub username)"
if (!$user) { throw "Username required." }
$password = Read-Host "Choose a unique long Aria Index password (prefer 20+ random characters)" -AsSecureString
$token = Read-Host "GitHub fine-grained token: Aria-Index ONLY, Contents Read" -AsSecureString
function Unprotect([Security.SecureString]$secret) {
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secret)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}
function Clear-SetupEnvironment {
    foreach ($name in @("ARIA_INDEX_GATEWAY_READ_TOKEN","ARIA_INDEX_LOGIN_USERNAME","ARIA_INDEX_LOGIN_PASSWORD","ARIA_INDEX_SESSION_KEY","ARIA_MB_INDEX_PUBLIC_KEY_BASE64")) {
        Remove-Item "Env:$name" -ErrorAction SilentlyContinue
    }
}
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
$key = -join ($bytes | ForEach-Object { $_.ToString("x2") })
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("aria-gateway-" + [Guid]::NewGuid().ToString("N") + ".json")
try {
    $env:ARIA_INDEX_GATEWAY_READ_TOKEN = Unprotect $token
    $env:ARIA_INDEX_LOGIN_USERNAME = $user
    $env:ARIA_INDEX_LOGIN_PASSWORD = Unprotect $password
    $env:ARIA_INDEX_SESSION_KEY = $key
    $env:ARIA_MB_INDEX_PUBLIC_KEY_BASE64 = $public
    & node prepare-secrets.mjs $tmp
    if ($LASTEXITCODE -ne 0) { throw "Unable to prepare credentials." }
    Clear-SetupEnvironment
    Write-Host "Deploying private catalog gateway with Wrangler..."
    # Reuses existing Wrangler login; no Cloudflare token copied from the account.
    $output = & npx --yes wrangler@4.157.0 deploy --config wrangler.jsonc --secrets-file $tmp 2>&1
    $exit = $LASTEXITCODE
    if ($exit -ne 0) {
        Write-Host "Wrangler returned exit code $exit. Inspect the terminal or run wrangler whoami."
        throw "Gateway deployment not verified."
    }
    $urls = [regex]::Matches(($output -join "`n"),"https://aria-index-gateway\.[a-z0-9-]+\.workers\.dev") | ForEach-Object {$_.Value} | Select-Object -Unique
    $urls = @($urls)
    if ($urls.Count -ne 1) { throw "Could not identify the single Workers URL. Check Cloudflare dashboard." }
    $env:ARIA_INDEX_LOGIN_USERNAME = $user
    $env:ARIA_INDEX_LOGIN_PASSWORD = Unprotect $password
    $env:ARIA_MB_INDEX_PUBLIC_KEY_BASE64 = $public
    & node smoke.mjs $urls[0]
    if ($LASTEXITCODE -ne 0) { throw "Deploy returned a URL but the authenticated private channel/range smoke did not pass." }
    Write-Host ("Gateway verified: " + $urls[0])
    Write-Host "Send only this public gateway URL to Sr.Cha. Keep the login/password private."
} finally {
    Clear-SetupEnvironment
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    [Array]::Clear($bytes,0,$bytes.Length)
    $key = ""
    $password.Dispose()
    $token.Dispose()
}

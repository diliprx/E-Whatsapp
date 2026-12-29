<#
 Generates a local .env with RANDOM development secrets from .env.example.
 Refuses to overwrite an existing .env. The file is gitignored. Secrets are never printed.
#>
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = Join-Path $root '.env'
if (Test-Path $target) { Write-Host '.env already exists - not overwriting.'; exit 0 }

function New-RandomB64([int]$bytes) {
  $b = New-Object byte[] $bytes
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  [Convert]::ToBase64String($b)
}
function New-RandomToken([int]$bytes) { (New-RandomB64 $bytes).Replace('+','A').Replace('/','B').Replace('=','') }

$lines = Get-Content (Join-Path $root '.env.example') | ForEach-Object {
  if ($_ -match '^(POSTGRES_ADMIN_USER)=')       { 'POSTGRES_ADMIN_USER=pgadmin_' + (New-RandomToken 4).ToLower() }
  elseif ($_ -match '^(POSTGRES_ADMIN_PASSWORD|DB_MIGRATOR_PASSWORD|DB_APP_PASSWORD|REDIS_PASSWORD)=') { $Matches[1] + '=' + (New-RandomToken 24) }
  elseif ($_ -match '^(APP_ENCRYPTION_KEY|APP_HMAC_KEY)=') { $Matches[1] + '=' + (New-RandomB64 32) }
  else { $_ }
}
[System.IO.File]::WriteAllLines($target, $lines, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "Created $target with random development secrets (not shown)."

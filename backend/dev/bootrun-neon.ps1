# Local dev helper: run the backend against the Neon branch described in ../.env.local
# (written by `neon deploy` / `neon env pull`). Secrets are never printed.
# Uses the direct (unpooled) endpoint: the app has its own small Hikari pool and Liquibase
# migrations are safest on a direct connection. Render will use the same three variables.
$envFile = Join-Path $PSScriptRoot '..\..\.env.local'
$line = Get-Content $envFile | Where-Object { $_ -like 'DATABASE_URL_UNPOOLED=*' } | Select-Object -First 1
if (-not $line) { throw "DATABASE_URL_UNPOOLED not found in $envFile" }
$url = $line.Substring($line.IndexOf('=') + 1).Trim('"')
if ($url -notmatch '^postgres(?:ql)?://([^:]+):([^@]+)@([^/]+)/([^?]+)') { throw 'Unexpected DATABASE_URL format' }
$env:DB_USERNAME = $Matches[1]
$env:DB_PASSWORD = [System.Uri]::UnescapeDataString($Matches[2])
$env:DB_URL = "jdbc:postgresql://$($Matches[3])/$($Matches[4])?sslmode=require"
Write-Host "Backend -> $($env:DB_URL) as $($env:DB_USERNAME)"
Set-Location (Join-Path $PSScriptRoot '..')
& .\gradlew.bat bootRun

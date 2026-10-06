param([string[]] $GradleArguments = @('test', 'bootJar'))

$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskSettings = @{}
Get-Content -LiteralPath (Join-Path $taskRoot '.env') | ForEach-Object {
    if ($_ -match '^\s*(DB_URL|DB_USERNAME|DB_PASSWORD)\s*=(.*)$') {
        $taskSettings[$matches[1]] = $matches[2].Trim()
    }
}
if ($taskSettings['DB_URL'] -notmatch '^jdbc:postgresql://([^/:?]+)(?::(\d+))?/([^?]+)(?:\?(.*))?$') {
    throw 'DB_URL must be a PostgreSQL JDBC URL.'
}
$taskDbHost = $matches[1]
$taskDbPort = if ($matches[2]) { $matches[2] } else { '5432' }
$taskDbName = $matches[3]
$taskQuery = $matches[4]
if ($taskQuery -match '(?i)(^|&)currentSchema=') {
    throw 'Use a base DB_URL without currentSchema; this script supplies an isolated schema.'
}
$taskPsql = (Get-Command psql -ErrorAction SilentlyContinue).Source
if (!$taskPsql) {
    $taskPsql = 'C:\Program Files\PostgreSQL\17\bin\psql.exe'
}
if (!(Test-Path -LiteralPath $taskPsql)) { throw 'PostgreSQL psql is required.' }
$taskSchema = 'fairplay_test_' + [Guid]::NewGuid().ToString('N')
$taskSeparator = if ($taskQuery) { '&' } elseif ($taskSettings['DB_URL'].Contains('?')) { '' } else { '?' }
$taskPreviousEnv = @{}
$taskEnvNames = @('PGPASSWORD', 'FAIRPLAY_TEST_DB_URL', 'FAIRPLAY_TEST_DB_USERNAME',
    'FAIRPLAY_TEST_DB_PASSWORD', 'SPRING_FLYWAY_DEFAULT_SCHEMA',
    'SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE', 'SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE')
foreach ($taskName in $taskEnvNames) {
    $taskPreviousEnv[$taskName] = [Environment]::GetEnvironmentVariable($taskName, 'Process')
}
$taskCreated = $false
try {
    $env:PGPASSWORD = $taskSettings['DB_PASSWORD']
    & $taskPsql -h $taskDbHost -p $taskDbPort -U $taskSettings['DB_USERNAME'] -d $taskDbName -X -v ON_ERROR_STOP=1 -c "CREATE SCHEMA $taskSchema"
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the isolated test schema.' }
    $taskCreated = $true
    $env:FAIRPLAY_TEST_DB_URL = $taskSettings['DB_URL'] + $taskSeparator + 'currentSchema=' + $taskSchema
    $env:FAIRPLAY_TEST_DB_USERNAME = $taskSettings['DB_USERNAME']
    $env:FAIRPLAY_TEST_DB_PASSWORD = $taskSettings['DB_PASSWORD']
    $env:SPRING_FLYWAY_DEFAULT_SCHEMA = $taskSchema
    # Multiple cached test application contexts must not each reserve ten idle connections.
    if (!$env:SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE) { $env:SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = '5' }
    if (!$env:SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE) { $env:SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE = '1' }
    Push-Location $taskRoot
    try {
        & .\gradlew.bat @GradleArguments
        $taskResult = $LASTEXITCODE
    } finally { Pop-Location }
} finally {
    if ($taskCreated -and $taskSchema -match '^fairplay_test_[a-f0-9]{32}$') {
        & $taskPsql -h $taskDbHost -p $taskDbPort -U $taskSettings['DB_USERNAME'] -d $taskDbName -X -v ON_ERROR_STOP=1 -c "DROP SCHEMA $taskSchema CASCADE"
        if ($LASTEXITCODE -ne 0) { Write-Warning "Test schema cleanup failed: $taskSchema" }
    }
    foreach ($taskName in $taskEnvNames) {
        [Environment]::SetEnvironmentVariable($taskName, $taskPreviousEnv[$taskName], 'Process')
    }
}
exit $taskResult

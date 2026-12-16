param(
    [string] $Test,
    [switch] $Clean,
    [switch] $Offline
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$maven = Join-Path $projectRoot 'mvnw.cmd'
if (!(Test-Path -LiteralPath $maven)) { throw 'Maven Wrapper is missing: mvnw.cmd' }

$mavenArgs = @('--batch-mode', '--no-transfer-progress')
if ($Offline) { $mavenArgs += '--offline' }
if ($Clean) { $mavenArgs += 'clean' }
$mavenArgs += 'test'
if ($Test) { $mavenArgs += "-Dtest=$Test" }

Write-Host "Running local tests with $maven"
Push-Location $projectRoot
try {
    & $maven @mavenArgs
    $testExitCode = $LASTEXITCODE
} finally {
    Pop-Location
}
if ($testExitCode -eq 0) {
    Write-Host 'Local tests passed. Reports: target/surefire-reports/'
} else {
    Write-Host 'Local tests failed. Check the Maven output and target/surefire-reports/.'
}
exit $testExitCode

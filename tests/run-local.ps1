param(
    [string] $Test,
    [switch] $Clean,
    [switch] $Offline
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$localMaven = Join-Path $projectRoot '.mvn/apache-maven-3.9.11/bin/mvn.cmd'
$mavenCommand = Get-Command mvn.cmd, mvn -ErrorAction SilentlyContinue | Select-Object -First 1
if (Test-Path -LiteralPath $localMaven) {
    $maven = $localMaven
} elseif ($mavenCommand) {
    $maven = $mavenCommand.Source
} else {
    Write-Error 'Maven was not found. Install Maven or place Maven 3.9.11 in .mvn/apache-maven-3.9.11.'
    exit 1
}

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

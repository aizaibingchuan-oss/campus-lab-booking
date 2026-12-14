$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$marker = Join-Path $project '.runtime/app.pid'
if (-not (Test-Path -LiteralPath $marker)) { return }
$processId = [int](Get-Content -LiteralPath $marker -Raw).Trim()
$process = Get-CimInstance Win32_Process -Filter "ProcessId = $processId"
if (-not $process) { return }
$expectedJar = Join-Path $project 'target/lab-device-booking-practice-0.0.1-SNAPSHOT.jar'
if ($process.Name -ne 'java.exe' -or $process.CommandLine -notlike "*$expectedJar*") {
    throw 'PID 与跟练项目不匹配。请从实际启动该进程的窗口结束应用。'
}
Stop-Process -Id $processId
Wait-Process -Id $processId -Timeout 10 -ErrorAction SilentlyContinue
Write-Output 'Stopped booking application on port 18082.'

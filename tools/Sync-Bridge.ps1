# Copies the Python bridge from the Windows app, where it is written and tested. -Check only says whether it differs.
param([switch]$Check)
$from = Join-Path $PSScriptRoot '..\..\iPhone-Utilities-WinUI\IPhoneUtilities.Windows\Bridge'
$to = Join-Path $PSScriptRoot '..\app\src\main\python'
$different = 0
foreach ($name in 'iphone_bridge.py', 'real_phone.py', 'live_video.py', 'pacing.py', 'phone_errors.py', 'phone_files.py', 'phone_log.py') {
    $source = Join-Path $from $name; $target = Join-Path $to $name
    if ((Test-Path $target) -and (Get-FileHash $source).Hash -eq (Get-FileHash $target).Hash) { continue }
    $different++
    if ($Check) { "Different: $name" } else { Copy-Item $source $target; "Copied: $name" }
}
if ($Check -and $different) { exit 1 }
"$different different."

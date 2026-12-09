# Registers (or replaces) the Windows scheduled task that runs the daily investigation at 10:00.
#  - Runs as you, only while you are logged on (Claude Code's sign-in belongs to your Windows user,
#    and Windows does not need to store your password).
#  - Missed because the laptop was off or asleep: runs as soon as it is available again.
#  - Retries happen inside the run: `eo-runner daily` wakes the backend, then tries up to 4 times an hour
#    apart (runner.daily in application.yml). Task Scheduler's RestartCount only restarts a task that fails
#    to start, not one that exits non-zero, so it is not used. The time limit covers the longest run (~4.5 h).
# Remove it with: Unregister-ScheduledTask -TaskName "EO Sentinel daily investigation"
param([string]$At = '10:00')

$script = Join-Path $PSScriptRoot 'daily.cmd'
$action = New-ScheduledTaskAction -Execute 'cmd.exe' -Argument "/c `"$script`""
$trigger = New-ScheduledTaskTrigger -Daily -At $At
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 5) `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName 'EO Sentinel daily investigation' -Action $action -Trigger $trigger `
    -Settings $settings -Force `
    -Description 'EO Sentinel: start today''s UAT investigation, collect the logs, analyse with Claude Code.'

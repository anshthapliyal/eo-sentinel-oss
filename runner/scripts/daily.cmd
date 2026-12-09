@echo off
rem The daily investigation, run by the Windows scheduled task "EO Sentinel daily investigation"
rem (see scripts\register-daily-task.ps1). Runs from the runner folder so config\ and workspaces\ are found,
rem and appends everything it prints to logs\daily.log. Exit code 0 when today's job is finished.
rem The daily command retries by itself (it wakes the backend, then makes up to 4 attempts an hour apart; see
rem runner.daily in application.yml), because Task Scheduler does not restart a task that exits non-zero.
title EO Sentinel daily investigation
cd /d "%~dp0.."
if not exist logs mkdir logs
if not exist build\libs\eo-runner.jar (
  echo %date% %time% build\libs\eo-runner.jar is missing: run gradlew bootJar in %cd% >> logs\daily.log
  exit /b 2
)
echo EO Sentinel daily investigation is running. Leave this window open (it can take a few hours if the VPN is down); the log is %cd%\logs\daily.log
echo ==== %date% %time% >> logs\daily.log
java -jar build\libs\eo-runner.jar daily >> logs\daily.log 2>&1
set RESULT=%errorlevel%
echo ==== finished with exit code %RESULT% >> logs\daily.log
exit /b %RESULT%

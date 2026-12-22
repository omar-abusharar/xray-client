@echo off
rem Double-click to start the full-tunnel VPN. Accept the UAC prompt; press Ctrl+C in the VPN window to stop (closing it skips the cleanup).
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-tunnel.ps1"

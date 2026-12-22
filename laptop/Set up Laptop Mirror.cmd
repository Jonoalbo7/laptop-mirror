@echo off
title Laptop Mirror setup
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup-laptop.ps1" %*
echo.
pause

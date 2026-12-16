@echo off
rem Same as Myst.vbs but keeps a console open so errors are visible.
cd /d "%~dp0"
runtime\bin\java.exe -Xmx256m -Dmyst.home="%~dp0." -jar lib\myst.jar %*
pause

@echo off
setlocal enabledelayedexpansion
for %%F in ("%~dp0AgendaAdv\app\agenda-adv-javafx-*.jar") do (
    if exist "%~dp0AgendaAdv\runtime\bin\javaw.exe" (
        cd /d "%~dp0AgendaAdv"
        start "" "%~dp0AgendaAdv\runtime\bin\javaw.exe" --enable-native-access=ALL-UNNAMED -jar "%%~fF"
        exit /b 0
    )
)
for %%F in ("%~dp0app\agenda-adv-javafx-*.jar") do (
    if exist "%~dp0runtime\bin\javaw.exe" (
        cd /d "%~dp0"
        start "" "%~dp0runtime\bin\javaw.exe" --enable-native-access=ALL-UNNAMED -jar "%%~fF"
        exit /b 0
    )
)
if exist "%~dp0AgendaAdv\AgendaAdv.exe" (
    cd /d "%~dp0AgendaAdv"
    start "" "%~dp0AgendaAdv\AgendaAdv.exe"
) else if exist "%~dp0AgendaAdv.exe" (
    cd /d "%~dp0"
    start "" "%~dp0AgendaAdv.exe"
)

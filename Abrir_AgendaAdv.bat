@echo off
if exist "%~dp0AgendaAdv\runtime\bin\javaw.exe" (
    cd /d "%~dp0AgendaAdv"
    start "" "%~dp0AgendaAdv\runtime\bin\javaw.exe" --enable-native-access=ALL-UNNAMED -jar "%~dp0AgendaAdv\app\agenda-adv-javafx-1.0.0.jar"
) else if exist "%~dp0runtime\bin\javaw.exe" (
    cd /d "%~dp0"
    start "" "%~dp0runtime\bin\javaw.exe" --enable-native-access=ALL-UNNAMED -jar "%~dp0app\agenda-adv-javafx-1.0.0.jar"
) else if exist "%~dp0AgendaAdv\AgendaAdv.exe" (
    cd /d "%~dp0AgendaAdv"
    start "" "%~dp0AgendaAdv\AgendaAdv.exe"
) else if exist "%~dp0AgendaAdv.exe" (
    cd /d "%~dp0"
    start "" "%~dp0AgendaAdv.exe"
)

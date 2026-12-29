@echo off
setlocal
set APK=%~1
if "%APK%"=="" set APK=CamaraFull-1.1.0.apk
where adb >nul 2>nul
if errorlevel 1 (
  echo adb no esta en PATH. Instala Android Platform-Tools o usa la instalacion manual.
  pause
  exit /b 1
)
adb devices
echo Desinstalando version anterior de com.yilocal.control (si existe)...
adb uninstall com.yilocal.control
echo Instalando %APK% ...
adb install -r -d "%APK%"
echo Listo. Abre CamaraFull en el telefono.
pause

@echo off
REM 一键编译 Debug 并安装到已连接手机（无需打开 Android Studio）
setlocal
cd /d "%~dp0"

echo ==== 1/2 编译 Debug APK ====
call gradlew.bat :app:assembleDebug
if errorlevel 1 (
  echo.
  echo [失败] 编译失败，请检查上面的错误。
  pause
  exit /b 1
)

echo.
echo ==== 2/2 安装到设备 (adb install -r) ====
adb install -r "app\build\outputs\apk\debug\app-debug.apk"
if errorlevel 1 (
  echo.
  echo [失败] 安装失败，请确认：手机已用 USB 连接并开启“USB 调试”。
  pause
  exit /b 1
)

echo.
echo [成功] 已安装到设备。
echo 正在尝试启动 App...
adb shell monkey -p com.ggec.iot -c android.intent.category.LAUNCHER 1 >nul 2>&1

pause

@echo off
chcp 65001 >nul
setlocal
set "ROOT=D:\Program Files\AndroidDev"
set "JAVA_HOME=%ROOT%\jdk-17.0.2"
set "ANDROID_HOME=%ROOT%\sdk"
set "ANDROID_SDK_ROOT=%ROOT%\sdk"
set "GRADLE_USER_HOME=%ROOT%\gradle-home"
set "PATH=%JAVA_HOME%\bin;%ROOT%\gradle-8.7\bin;%ANDROID_HOME%\platform-tools;%PATH%"
cd /d "%~dp0"
echo [1/2] 编译 release 包 ...
call "%ROOT%\gradle-8.7\bin\gradle.bat" :app:assembleRelease --console=plain
if errorlevel 1 goto fail
echo.
echo [2/2] 完成，产物：
dir /b "app\build\outputs\apk\release"
echo.
echo 提示：仓库不含 keystore，未签名包需先放回 keystore\avplayer.keystore 才能生成可安装的签名包。
pause
exit /b 0
:fail
echo.
echo 编译失败，请看上面的错误信息。
pause
exit /b 1
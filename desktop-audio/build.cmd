@echo off
rem Builds rebit_audio.dll (WASAPI + ASIO + Media Foundation, JNI) with MSVC x64.
rem   build.cmd          -> build\rebit_audio.dll
rem   build.cmd test     -> builds and runs the native unit tests
rem Needs Visual Studio 2019+ with the C++ workload, JAVA_HOME (for jni.h), and the
rem Steinberg ASIO SDK unpacked at third_party\ASIOSDK (see README.md).
setlocal EnableDelayedExpansion
set "HERE=%~dp0"
set "SDK=%HERE%third_party\ASIOSDK"
set "OUT=%HERE%build"

if not exist "%SDK%\common\asio.h" (
  echo ASIO SDK missing: unpack ASIO-SDK_2.3.4 to %SDK%
  exit /b 1
)
if "%JAVA_HOME%"=="" (
  echo JAVA_HOME is not set
  exit /b 1
)

rem Through a temp file: for /f mangles a quoted path that contains "(x86)".
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
set "VSDIR="
"!VSWHERE!" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath > "%TEMP%\rebit_vsdir.txt"
set /p VSDIR=<"%TEMP%\rebit_vsdir.txt"
del "%TEMP%\rebit_vsdir.txt" >nul 2>&1
if "!VSDIR!"=="" (
  echo Visual Studio with the C++ x64 tools was not found
  exit /b 1
)
call "!VSDIR!\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1

if not exist "%OUT%" mkdir "%OUT%"
pushd "%OUT%"

set CFLAGS=/nologo /std:c++17 /O2 /EHsc /MT /W3 /DNOMINMAX /D_CRT_SECURE_NO_WARNINGS

if /i "%~1"=="test" goto test

cl %CFLAGS% /I"%HERE%src" /I"%SDK%\common" /I"%SDK%\host" /I"%SDK%\host\pc" /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" /LD /Fe:rebit_audio.dll "%HERE%src\jni_bridge.cpp" "%HERE%src\wasapi_output.cpp" "%HERE%src\asio_output.cpp" "%HERE%src\mf_decoder.cpp" "%SDK%\common\asio.cpp" "%SDK%\host\asiodrivers.cpp" "%SDK%\host\pc\asiolist.cpp" /link ole32.lib oleaut32.lib uuid.lib advapi32.lib user32.lib avrt.lib mfplat.lib mfreadwrite.lib mfuuid.lib propsys.lib shell32.lib crypt32.lib
set RC=%ERRORLEVEL%
popd
exit /b %RC%

:test
cl %CFLAGS% /I"%HERE%src" /Fe:native_tests.exe "%HERE%tests\native_tests.cpp"
if errorlevel 1 (
  popd
  exit /b 1
)
"%OUT%\native_tests.exe"
set RC=%ERRORLEVEL%
popd
exit /b %RC%

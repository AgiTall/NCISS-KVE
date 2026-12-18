@echo off
cd /d "%~dp0"

echo ==================================================
echo   Starting NCIS-KVE (http://127.0.0.1:8000)
echo ==================================================
echo.

set "JAVA_EXE=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if "%JAVA_EXE%"=="java" (
    for /d %%D in ("%USERPROFILE%\.vscode\extensions\redhat.java-*\jre\*") do (
        if exist "%%D\bin\java.exe" (
            set "JAVA_HOME=%%D"
            set "JAVA_EXE=%%D\bin\java.exe"
        )
    )
)

if exist "build\libs\ncis-kve-1.0.0.jar" (
    "%JAVA_EXE%" -jar "build\libs\ncis-kve-1.0.0.jar"
) else (
    if not exist "gradlew.bat" (
        echo [ERROR] gradlew.bat not found in current folder!
        pause
        exit /b 1
    )
    call gradlew.bat bootRun
)

if %ERRORLEVEL% neq 0 (
    echo.
    echo [ERROR] Application exited with code %ERRORLEVEL%.
    pause
)

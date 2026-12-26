@echo off
setlocal enabledelayedexpansion
:: Always run inside the Deployment folder
cd /d "%~dp0"
title Tomato Live Server

echo =======================================================
echo   Starting Tomato Live (Backend + React Console)
echo =======================================================
echo.

:: Resolve Java 17+ executable (JAVA_HOME -> Adoptium JDK 17/21 -> PATH)
set "JAVA_CMD="
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_CMD=%JAVA_HOME%\bin\java.exe"
)
if not defined JAVA_CMD (
    for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-21*" "C:\Program Files\Eclipse Adoptium\jdk-17*") do (
        if exist "%%~fD\bin\java.exe" if not defined JAVA_CMD set "JAVA_CMD=%%~fD\bin\java.exe"
    )
)
if not defined JAVA_CMD (
    for /f "delims=" %%J in ('where java 2^>nul') do (
        if not defined JAVA_CMD set "JAVA_CMD=%%J"
    )
)

if not defined JAVA_CMD (
    echo [ERROR] Java 17 or 21 was not found.
    echo Set JAVA_HOME to your JDK folder or install Eclipse Adoptium JDK 17/21.
    pause
    exit /b 1
)

if not exist "TomatoLiveBackend.jar" (
    echo [ERROR] TomatoLiveBackend.jar was not found in "%~dp0".
    echo Run .\Deployment\update-deployment.ps1 first.
    pause
    exit /b 1
)

if not exist "application.properties" (
    echo [ERROR] application.properties was not found in "%~dp0".
    echo Copy application.properties.example to application.properties and fill in passwords/keys.
    pause
    exit /b 1
)

if not exist "static\index.html" (
    echo [WARN] static\index.html was not found. Frontend UI will not be served until you build and copy frontend\dist\* into Deployment\static\.
)

if not exist "logs" mkdir "logs"

:: Read server.port from external application.properties (default 8090)
set "SERVER_PORT=8090"
for /f "tokens=2 delims==" %%A in ('findstr /r /c:"^server\.port=" application.properties 2^>nul') do (
    set "SERVER_PORT=%%A"
)
set "SERVER_PORT=%SERVER_PORT: =%"

echo Java      : "%JAVA_CMD%"
echo Config    : file:./application.properties
echo Frontend  : file:./static/
echo App URL   : http://localhost:%SERVER_PORT%
echo OpenAPI   : http://localhost:%SERVER_PORT%/docs
echo.

:: Open browser after 6 seconds while Spring Boot boots
start /b cmd /c "timeout /t 6 >nul & start http://localhost:%SERVER_PORT%"

"%JAVA_CMD%" -XX:MaxRAMPercentage=65.0 -jar TomatoLiveBackend.jar --spring.config.additional-location=file:./application.properties

echo.
pause

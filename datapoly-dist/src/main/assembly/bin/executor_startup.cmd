@echo off
title datapoly-executor
setlocal
cls

::需要启动的Java类
set APP_MAINCLASS=com.cs.executor.ExecutorApplication

::Java应用根目录
set APP_HOME=%~dp0
set APP_HOME=%APP_HOME%\..\
cd %APP_HOME%
set APP_HOME=%cd%

set APP_BIN_PATH=%APP_HOME%\bin
set APP_LIB_PATH=%APP_HOME%\lib\common
set APP_EXT_PATH=%APP_HOME%\lib\webmvc
set APP_ROLE_PATH=%APP_HOME%\lib\executor
set APP_CONF_PATH=%APP_HOME%\conf\executor
set APP_DRIVERS_PATH=%APP_HOME%\drivers

::读取配置文件参数（set "%%i" 带引号赋值: 值含 & | < > 等字符时不会被截断或当成命令执行）.
for /f "delims=" %%i in ('type "%APP_HOME%\conf\config.ini"^| find /i "="') do set "%%i"

::DEBUG_OPTS 默认留空: 生产启动器不开 JDWP 远程调试（-Xdebug 自 JDK 22 起每次启动告警且将被移除）.
::需要远程调试时取消下一行的注释（端口: manager 19090 / executor 19092 / gateway 19091；勿用 1809x，
:: 那是各服务的 actuator 管理端口，同一 JVM 内会与之冲突）.
::set DEBUG_OPTS=-Xdebug -Xrunjdwp:transport=dt_socket,server=y,suspend=n,address=19092
set DEBUG_OPTS=
::java虚拟机启动参数（堆 4G、年轻代/老年代 1:3，理由见 datapolyctl.sh 注释）。
::环境变量 JAVA_OPTS（含上面从 config.ini 读入的同名键）非空时【整体替换】下一行的内置缺省，语义同 datapolyctl.sh：
::小内存主机 set JAVA_OPTS=-Xmx512m；未定义或为空即内置缺省。替换语义下非内存参数（-Dfile.encoding=UTF-8 等）需要时自己带上。
::值不加外层引号：JAVA_OPTS 按空格分词传给 java（java.exe 会解析参数里的引号，含空格的单个参数可写成 set "JAVA_OPTS=-Dx="a b""）
if not defined JAVA_OPTS set "JAVA_OPTS=-server -Xms4096m -Xmx4096m -Xmn1024m -XX:+DisableExplicitGC %DEBUG_OPTS% -Djava.awt.headless=true -Dfile.encoding=UTF-8 -Doracle.jdbc.J2EE13Compliant=true"

::打印环境信息
echo System Information:
echo ********************************************************
echo COMPUTERNAME=%COMPUTERNAME%
echo OS=%OS%
echo.
echo APP_HOME=%APP_HOME%
echo APP_MAINCLASS=%APP_MAINCLASS%
echo CLASSPATH=%APP_CONF_PATH%;%APP_LIB_PATH%\*;%APP_EXT_PATH%\*;%APP_ROLE_PATH%\*
echo CURRENT_DATE=%date% %time%:~0,8%
echo ********************************************************

::执行java
echo Starting %APP_MAINCLASS% ...
echo java -classpath %APP_CONF_PATH%;%APP_LIB_PATH%\*;%APP_EXT_PATH%\*;%APP_ROLE_PATH%\* %JAVA_OPTS% %APP_MAINCLASS%
echo .
java -classpath %APP_CONF_PATH%;%APP_LIB_PATH%\*;%APP_EXT_PATH%\*;%APP_ROLE_PATH%\* %JAVA_OPTS% %APP_MAINCLASS%

:exit
pause

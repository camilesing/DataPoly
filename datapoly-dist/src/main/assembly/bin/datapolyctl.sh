#!/usr/bin/env bash

USAGE="Usage: datapolyctl.sh (start|stop|status) <manager|executor|gateway> "
# if no args specified, show usage
if [ $# -le 1 ]; then
  echo $USAGE
  exit 1
fi

operator=$1
shift
module=$1
shift

echo "Begin $operator $module......"

APP_HOME="${BASH_SOURCE-$0}"
APP_HOME="$(dirname "${APP_HOME}")"
APP_HOME="$(cd "${APP_HOME}"; pwd)"
APP_HOME="$(cd "$(dirname "${APP_HOME}")"; pwd)"
APP_BIN_PATH=$APP_HOME/bin
APP_CONF_PATH=$APP_HOME/conf
APP_LIB_COMMON_PATH=$APP_HOME/lib/common
APP_LIB_EXECUTOR_PATH=$APP_HOME/lib/executor
APP_LIB_GATEWAY_PATH=$APP_HOME/lib/gateway
APP_LIB_MANAGER_PATH=$APP_HOME/lib/manager
APP_PID_FILE="${APP_HOME}/run/${module}.pid"
APP_RUN_LOG="${APP_HOME}/run/run_${module}.log"

# 定义配置读取函数（兼容 macOS / Linux）
get_config_value() {
    local key=$1
    local file=$2
    grep "^${key}=" "$file" | cut -d'=' -f2- | tr -d '\r'
}

# 读取配置项
export APP_DRIVERS_PATH=$APP_HOME/drivers
export MANAGER_HOST=$(get_config_value "MANAGER_HOST" "${APP_CONF_PATH}/config.ini")
export MANAGER_PORT=$(get_config_value "MANAGER_PORT" "${APP_CONF_PATH}/config.ini")
export EXECUTOR_PORT=$(get_config_value "EXECUTOR_PORT" "${APP_CONF_PATH}/config.ini")
export GATEWAY_PORT=$(get_config_value "GATEWAY_PORT" "${APP_CONF_PATH}/config.ini")
export DB_TYPE=$(get_config_value "DB_TYPE" "${APP_CONF_PATH}/config.ini")
export MYSQLDB_HOST=$(get_config_value "MYSQLDB_HOST" "${APP_CONF_PATH}/config.ini")
export MYSQLDB_PORT=$(get_config_value "MYSQLDB_PORT" "${APP_CONF_PATH}/config.ini")
export MYSQLDB_NAME=$(get_config_value "MYSQLDB_NAME" "${APP_CONF_PATH}/config.ini")
export MYSQLDB_USERNAME=$(get_config_value "MYSQLDB_USERNAME" "${APP_CONF_PATH}/config.ini")
export MYSQLDB_PASSWORD=$(get_config_value "MYSQLDB_PASSWORD" "${APP_CONF_PATH}/config.ini")
export PGDB_HOST=$(get_config_value "PGDB_HOST" "${APP_CONF_PATH}/config.ini")
export PGDB_PORT=$(get_config_value "PGDB_PORT" "${APP_CONF_PATH}/config.ini")
export PGDB_NAME=$(get_config_value "PGDB_NAME" "${APP_CONF_PATH}/config.ini")
export PGDB_USERNAME=$(get_config_value "PGDB_USERNAME" "${APP_CONF_PATH}/config.ini")
export PGDB_PASSWORD=$(get_config_value "PGDB_PASSWORD" "${APP_CONF_PATH}/config.ini")
export DATAPOLY_MANAGER_URL=$(get_config_value "DATAPOLY_MANAGER_URL" "${APP_CONF_PATH}/config.ini")
export DATAPOLY_GATEWAY_URL=$(get_config_value "DATAPOLY_GATEWAY_URL" "${APP_CONF_PATH}/config.ini")

# 仅在 config.ini 里确实配置了值时才导出——否则会把布尔/数值属性（加密开关、enabled、
# TTL）导出成空串，宽松绑定会因无法转换而启动失败。上面那些键缺省即空，所以无条件导出。
export_if_set() {
    local key=$1
    local value=$(get_config_value "$key" "${APP_CONF_PATH}/config.ini")
    if [ -n "$value" ]; then
        export "$key=$value"
    fi
}

# 数据源账号密码加密开关与登录会话有效期：三个服务的 application.yaml 都从这两个环境变量读，
# Windows 启动脚本逐行读入整个 config.ini；这里不导出，改成 true / 改短 TTL 都不会生效
export_if_set "DATAPOLY_DS_ENCRYPT"
export_if_set "DATAPOLY_SECURITY_LOGIN_TOKEN_TTL_SECONDS"

# 飞书登录（datapoly-extension-feishu 扩展模块）：config.ini 里留空即关闭
export_if_set "DATAPOLY_FEISHU_ENABLED"
export_if_set "DATAPOLY_FEISHU_APP_ID"
export_if_set "DATAPOLY_FEISHU_APP_SECRET"
export_if_set "DATAPOLY_FEISHU_REDIRECT_URI"

# JSON 序列化时区：config.ini 没有该键（或留空）时不导出，后端回落 Asia/Shanghai 缺省。
# 不能无条件导出——空串会被 JacksonUtils 交给 TimeZone.getTimeZone("")，静默解析成 GMT、时间少 8 小时
export_if_set "JSON_TIMEZONE"

# JVM参数可以在这里设置
# 堆 4G、年轻代/老年代 1:3：长驻对象（Hazelcast token/API 响应缓存、Eureka、Spring 框架
# 对象）占堆内大头，老年代空间优先；年轻代 1G 足以容纳数据任务流式批次与 ≤200 行的
# 调试/预览结果集（线上观测：16 分钟仅 7 次 minor GC，老年代却 30 秒内 5→25 次 major GC）。
JVMFLAGS="-server -Xms4096m -Xmx4096m -Xmn1024m -XX:+DisableExplicitGC -Djava.awt.headless=true -Dfile.encoding=UTF-8 "

if [ "$JAVA_HOME" != "" ]; then
  JAVA="$JAVA_HOME/bin/java"
else
  JAVA=java
fi

# 配置classpath和启动类
# 文档用 sh 调用本脚本：Debian/Ubuntu 的 sh 是 dash，比较只能用 POSIX 的 = 与 [ ]
CLASSPATH=$APP_CONF_PATH
APP_MAIN_CLASS='com.cs.manager.ManagerApplication'
if [ "$module" = "manager" ]; then
  CLASSPATH="$APP_CONF_PATH/manager:$APP_LIB_COMMON_PATH/*:$APP_HOME/lib/webmvc/*:$APP_HOME/lib/manager/*"
  APP_MAIN_CLASS='com.cs.manager.ManagerApplication'
elif [ "$module" = "executor" ]; then
  CLASSPATH="$APP_CONF_PATH/executor:$APP_LIB_COMMON_PATH/*:$APP_HOME/lib/webmvc/*:$APP_HOME/lib/executor/*"
  APP_MAIN_CLASS='com.cs.executor.ExecutorApplication'
elif [ "$module" = "gateway" ]; then
  CLASSPATH="$APP_CONF_PATH/gateway:$APP_LIB_COMMON_PATH/*:$APP_HOME/lib/webflux/*:$APP_HOME/lib/gateway/*"
  APP_MAIN_CLASS='com.cs.gateway.GatewayApplication'
else
  echo "Error: No module named '$module' was found."
  exit 1
fi

# 执行命令
case $operator in
  (start)
    [ -d "${APP_HOME}/run" ] || mkdir -p "${APP_HOME}/run"
    cd "${APP_HOME}"
    echo -n `date +'%Y-%m-%d %H:%M:%S'`            >>"${APP_RUN_LOG}"
    echo "---- Start service [${module}] process. ">>"${APP_RUN_LOG}"
    res=`ps aux|grep java|grep "$APP_HOME"|grep $APP_MAIN_CLASS |grep -v grep|awk '{print $2}'`
    if [ -n "$res"  ]; then
       echo "$res program  [${module}] is already running"
       exit 1
    fi
    nohup "$JAVA" -cp "$CLASSPATH" $JVMFLAGS "$APP_MAIN_CLASS" >>"${APP_RUN_LOG}" 2>&1 &
    echo $! > "${APP_PID_FILE}"
    ;;

  (stop)
    PID_LIST=`ps -ef | grep java | grep "$APP_HOME" | grep "$APP_MAIN_CLASS" | awk '{print $2}'`
    if [ -z "$PID_LIST" ]; then
      echo "ERROR: The module server does not started!"
      exit 1
    fi
    printf "Stopping the module server ..."
    for PID in $PID_LIST ; do
        kill $PID > /dev/null 2>&1
    done

    TIMEOUT=60
    ELAPSED=0
    ALIVE=1
    while [ $ELAPSED -lt $TIMEOUT ] && [ $ALIVE -eq 1 ]; do
        printf "."
        sleep 1
        ELAPSED=$((ELAPSED + 1))
        ALIVE=0
        for PID in $PID_LIST ; do
          if ps -p $PID > /dev/null 2>&1; then
              ALIVE=1
              break
          fi
        done
    done
    echo ""
    for PID in $PID_LIST ; do
      if ps -p $PID > /dev/null 2>&1; then
          echo "WARN: process $PID did not exit within ${TIMEOUT}s, sending SIGKILL"
          kill -9 $PID > /dev/null 2>&1
      fi
    done
    echo "Stop OK, and PID: $PID_LIST"
    ;;

  (status)
    # 与 start / stop 同一口径，同时匹配本发行版的 APP_HOME 路径：同机多套发行版的主类名相同，
    # 只按主类名匹配会把别的发行版的进程算进来而误报 RUNNING
    serverCount=`ps -ef | grep java | grep "$APP_HOME" | grep "$APP_MAIN_CLASS" | grep -v "grep" | wc -l`
    state="STOP"
    #  font color - red
    state="[ \033[1;31m $state \033[0m ]"
    if [ "$serverCount" -gt 0 ];then
      state="RUNNING"
      # font color - green
      state="[ \033[1;32m $state \033[0m ]"
    fi
    printf "$module  $state\n"
    ;;

  (*)
    echo $USAGE
    exit 1
    ;;

esac
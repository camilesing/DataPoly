#!/bin/sh

# 容器专用单模块启动器（与发行包内面向裸机的两段式启动器刻意不同，见 sync_release_dir.sh）。
# JVM 参数：环境变量 JAVA_OPTS 非空时整体替换内置的缺省堆参数，未设置或为空即内置缺省，规则见下方「JVM参数」处。

module=$1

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

echo "Begin start $module......"
echo "Base Directory:${APP_HOME}"

export APP_DRIVERS_PATH=$APP_HOME/drivers

# JVM参数可以在这里设置（下方为内置缺省）
# 堆 4G、年轻代/老年代 1:3：长驻对象（Hazelcast token/API 响应缓存、Eureka、Spring 框架
# 对象）占堆内大头，老年代空间优先；年轻代 1G 足以容纳数据任务流式批次与 ≤200 行的
# 调试/预览结果集（线上观测：16 分钟仅 7 次 minor GC，老年代却 30 秒内 5→25 次 major GC）。
# -XX:+PerfDisableSharedMem: the JDK perfdata file lands in java.io.tmpdir; when the host
# bind-mounts /tmp (macOS Docker Desktop virtiofs), zeroing that 32KB mmap SIGBUSes the JVM
# at startup. Disabling shared-mem perfdata removes the mmap entirely.
#
# 环境变量 JAVA_OPTS 非空时【整体替换】上面的内置缺省，而不是追加（与发行包 datapolyctl.sh 同一语义）：
#   小内存主机： JAVA_OPTS="-Xmx512m"
#   大内存主机： JAVA_OPTS="-Xmx16g -XX:+UseZGC -XX:+PerfDisableSharedMem -Djava.awt.headless=true -Dfile.encoding=UTF-8"
#   不设置或为空串（compose 注入的空值同此）：行为与从前完全一致（内置缺省）。
# 因为是整体替换，内置缺省里的非内存参数（-XX:+PerfDisableSharedMem、-Dfile.encoding=UTF-8 等）需要时请在
# JAVA_OPTS 里自己带上。取值不要加外层引号：$JVMFLAGS 不加引号展开、按空白分词后逐个传给 java（整体加引号
# 会被当成一个参数）。分词只是按空白切分，sh 不会二次解析变量里的引号——写进去的引号会原样传给 java，所以
# 单个参数自身不能含空格（本启动器刻意不用 eval：那等于把 JAVA_OPTS 当 shell 代码执行）。
if [ -n "${JAVA_OPTS:-}" ]; then
  JVMFLAGS="$JAVA_OPTS"
else
  JVMFLAGS="-server -Xms4096m -Xmx4096m -Xmn1024m -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -Djava.awt.headless=true -Dfile.encoding=UTF-8 "
fi

if [ "$JAVA_HOME" != "" ]; then
  JAVA="$JAVA_HOME/bin/java"
else
  JAVA=java
fi

# 配置classpath和启动类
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

# 执行命令：保留一次自动重试（aarch64 首启 SIGBUS 等竞态可自愈），
# 但结尾必须以 JVM 的真实退出码退出——勿再加会吞掉失败状态的收尾 echo。
# 容器内本脚本是 PID 1、JVM 是其子进程：TERM/INT 必须显式转发给 JVM，
# 否则 docker stop 的优雅停机窗口形同虚设、超时后直接 SIGKILL。
[ -d "${APP_HOME}/run" ] || mkdir -p "${APP_HOME}/run"
echo "cd ${APP_HOME} && $JAVA -cp $CLASSPATH $JVMFLAGS $APP_MAIN_CLASS"
SIGNALED=0
runModule() {
  cd "${APP_HOME}"
  # set -f：JVMFLAGS（可能来自 JAVA_OPTS）按空白分词但不做路径名展开——cwd 是 APP_HOME，
  # 值里若含 * ? 等通配符（如 -Dpattern=a*b）而恰好匹配到文件，参数会被悄悄改写
  set -f
  "$JAVA" -cp "$CLASSPATH" $JVMFLAGS "$APP_MAIN_CLASS" &
  set +f
  CHILD=$!
  trap 'SIGNALED=1; kill -TERM "$CHILD" 2>/dev/null' TERM INT
  wait "$CHILD"
  status=$?
  if [ "$status" -gt 128 ] && [ "$SIGNALED" = "1" ]; then
    # wait was interrupted by the forwarded signal: the JVM is still shutting
    # down, reap its real exit code before deciding anything
    wait "$CHILD"
    status=$?
  fi
  trap - TERM INT
  return "$status"
}
runModule || {
  # capture the JVM exit code first: the `if` below already overwrites $?, so reading it
  # at the echo would always log "code 0"
  rc=$?
  if [ "$SIGNALED" = "1" ]; then
    # graceful stop requested by the container runtime — not a crash, do not retry
    exit 0
  fi
  # one automatic retry: startup races (e.g. aarch64 first-boot SIGBUS) leave the
  # container exited-0 otherwise; a single relaunch is enough to self-heal
  echo "JVM exited abnormally (code $rc), retrying once..."
  sleep 2
  runModule
}

exit $?

#!/usr/bin/env sh
# =============================================================================
# platform（GEO 数据服务）进程管理脚本（JAR 模式；中台基座宿主机可用）
# 用法：APP_HOME=/data/platform ENV_FILE=/data/platform/prod.env script/bin/platform.sh {start|stop|restart|status|logs}
# 约定：APP_HOME 下放 platform-bootstrap.jar、prod.env、logs/、platform.pid
# =============================================================================
set -eu

APP_HOME="${APP_HOME:-/data/platform}"
APP_JAR="${APP_JAR:-$APP_HOME/platform-bootstrap.jar}"
ENV_FILE="${ENV_FILE:-$APP_HOME/prod.env}"
PID_FILE="${PID_FILE:-$APP_HOME/platform.pid}"
LOG_PATH="${LOG_PATH:-$APP_HOME/logs}"
JAVA_BIN="${JAVA_BIN:-java}"
JAVA_OPTS="${JAVA_OPTS:--XX:MaxRAMPercentage=70 -XX:+UseG1GC -Duser.timezone=Asia/Shanghai}"
SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:-online}"
SERVER_PORT="${SERVER_PORT:-8088}"
START_TIMEOUT="${START_TIMEOUT:-90}"

if [ -f "$ENV_FILE" ]; then
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE"
    set +a
fi

mkdir -p "$LOG_PATH" "$(dirname "$PID_FILE")"

pid_of() {
    if [ -f "$PID_FILE" ]; then
        cat "$PID_FILE" 2>/dev/null || true
    fi
}

is_running() {
    pid="$(pid_of)"
    [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

health_ok() {
    if command -v curl >/dev/null 2>&1; then
        curl -fsS --max-time 3 "http://127.0.0.1:${SERVER_PORT}/actuator/health" >/dev/null 2>&1
    else
        return 1
    fi
}

start() {
    if is_running; then
        echo "platform already running (pid=$(pid_of))"
        return 0
    fi
    if [ ! -f "$APP_JAR" ]; then
        echo "ERROR: jar not found: $APP_JAR" >&2
        exit 1
    fi
    if [ "$SPRING_PROFILES_ACTIVE" = "online" ] && [ ! -f "$ENV_FILE" ]; then
        echo "WARN: ENV_FILE not found ($ENV_FILE); online profile requires env vars" >&2
    fi
    # shellcheck disable=SC2086
    nohup "$JAVA_BIN" $JAVA_OPTS -jar "$APP_JAR" \
        --spring.profiles.active="$SPRING_PROFILES_ACTIVE" \
        --server.port="$SERVER_PORT" \
        --logging.file.path="$LOG_PATH" \
        >> "$LOG_PATH/platform-stdout.log" 2>&1 &
    pid=$!
    echo "$pid" > "$PID_FILE"
    i=0
    while [ "$i" -lt "$START_TIMEOUT" ]; do
        if ! kill -0 "$pid" 2>/dev/null; then
            echo "ERROR: platform exited during startup; see $LOG_PATH/platform-error.log" >&2
            rm -f "$PID_FILE"
            exit 1
        fi
        if health_ok; then
            echo "platform started (pid=$pid, port=$SERVER_PORT, profile=$SPRING_PROFILES_ACTIVE)"
            return 0
        fi
        sleep 1
        i=$((i + 1))
    done
    echo "ERROR: platform did not become healthy within ${START_TIMEOUT}s (pid=$pid still running; check logs)" >&2
    exit 1
}

stop() {
    if ! is_running; then
        echo "platform not running"
        rm -f "$PID_FILE"
        return 0
    fi
    pid="$(pid_of)"
    echo "stopping platform (pid=$pid)..."
    kill -TERM "$pid" 2>/dev/null || true
    i=0
    while kill -0 "$pid" 2>/dev/null && [ "$i" -lt 40 ]; do
        sleep 1
        i=$((i + 1))
    done
    if kill -0 "$pid" 2>/dev/null; then
        echo "force killing (pid=$pid)"
        kill -KILL "$pid" 2>/dev/null || true
    fi
    rm -f "$PID_FILE"
    echo "platform stopped"
}

status() {
    if is_running; then
        echo "platform running (pid=$(pid_of), port=$SERVER_PORT, health=$(health_ok && echo UP || echo UNKNOWN))"
    else
        echo "platform stopped"
        exit 3
    fi
}

logs() {
    if [ -f "$LOG_PATH/platform-info.log" ]; then
        tail -n 200 -f "$LOG_PATH/platform-info.log"
    else
        tail -n 200 -f "$LOG_PATH/platform-stdout.log"
    fi
}

case "${1:-}" in
    start) start ;;
    stop) stop ;;
    restart) stop; start ;;
    status) status ;;
    logs) logs ;;
    *)
        echo "usage: $0 {start|stop|restart|status|logs}" >&2
        exit 2
        ;;
esac

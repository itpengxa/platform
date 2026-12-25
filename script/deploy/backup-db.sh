#!/usr/bin/env sh
# =============================================================================
# platform 数据库备份（只读 dump；中台基座建议 cron/定时任务执行）
# 用法：ENV_FILE=/data/platform/prod.env script/deploy/backup-db.sh
# 依赖：mysqldump、gzip、sha256sum（或 shasum）；MYSQL_URL 自动解析 host/port/db，
#       账号用 MYSQL_USER/MYSQL_PASSWORD；也可显式设置 DB_HOST/DB_PORT/DB_NAME。
# 输出：$BACKUP_DIR/platform_<YYYYmmdd_HHMMSS>.sql.gz + .sha256；按 BACKUP_RETENTION_DAYS 清理。
# =============================================================================
set -eu

ENV_FILE="${ENV_FILE:-/data/platform/prod.env}"
if [ -f "$ENV_FILE" ]; then
    set -a
    # shellcheck disable=SC1090
    . "$ENV_FILE"
    set +a
fi

BACKUP_DIR="${BACKUP_DIR:-/data/platform/backups}"
BACKUP_RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
MYSQL_USER="${MYSQL_USER:-platform}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:-}"
MYSQL_URL="${MYSQL_URL:-}"

# 从 JDBC URL 解析 host/port/db（jdbc:mysql://host:port/db?...）
if [ -z "${DB_HOST:-}" ] && [ -n "$MYSQL_URL" ]; then
    hostport="$(printf '%s' "$MYSQL_URL" | sed -E 's#^jdbc:mysql://([^/?]+)/([^?]+).*#\1#')"
    DB_NAME="${DB_NAME:-$(printf '%s' "$MYSQL_URL" | sed -E 's#^jdbc:mysql://([^/?]+)/([^?]+).*#\2#')}"
    DB_HOST="${hostport%%:*}"
    case "$hostport" in
        *:*) DB_PORT="${hostport##*:}" ;;
        *) DB_PORT=3306 ;;
    esac
fi
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-3306}"
DB_NAME="${DB_NAME:-platform}"

if [ -z "$MYSQL_PASSWORD" ] && [ -z "${DB_PASSWORD:-}" ]; then
    echo "ERROR: MYSQL_PASSWORD/DB_PASSWORD 未设置" >&2
    exit 1
fi
DB_PASSWORD="${DB_PASSWORD:-$MYSQL_PASSWORD}"
mkdir -p "$BACKUP_DIR"
ts="$(date +%Y%m%d_%H%M%S)"
out="$BACKUP_DIR/${DB_NAME}_${ts}.sql.gz"
tmp="$out.part"

echo "backup start: db=$DB_NAME host=$DB_HOST:$DB_PORT -> $out"
MYSQL_PWD="$DB_PASSWORD" mysqldump \
    -h "$DB_HOST" -P "$DB_PORT" -u "$MYSQL_USER" \
    --single-transaction --quick --routines --triggers --events \
    --set-gtid-purged=OFF --default-character-set=utf8mb4 --hex-blob \
    "$DB_NAME" | gzip -c > "$tmp"
mv "$tmp" "$out"
if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$out" > "$out.sha256"
else
    shasum -a 256 "$out" > "$out.sha256"
fi
ls -lh "$out"
echo "backup done: $(cat "$out.sha256")"

find "$BACKUP_DIR" -name "${DB_NAME}_*.sql.gz" -type f -mtime +"$BACKUP_RETENTION_DAYS" -print -delete || true
find "$BACKUP_DIR" -name "${DB_NAME}_*.sql.gz.sha256" -type f -mtime +"$BACKUP_RETENTION_DAYS" -print -delete || true

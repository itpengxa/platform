# 中台基座部署脚本/模板

> 完整规划见 [`docs/deploy/中台基座迁移与部署规划_20261225.md`](../../docs/deploy/中台基座迁移与部署规划_20261225.md)。

| 文件 | 用途 |
|------|------|
| `prod.env.example` | 产线环境变量模板（`online` profile；复制为 `prod.env` 后填写，已在 `.gitignore` 忽略） |
| `../bin/platform.sh` | 宿主机 JAR 模式启停/状态/日志：`APP_HOME=/data/platform ENV_FILE=/data/platform/prod.env script/bin/platform.sh start` |
| `../docker/docker-compose.yml` | Docker Compose（host 网络/本机 8088，复用中台 MySQL/Redis；`env_file` 读 `prod.env`） |
| `nginx-geo.conf.example` | Nginx 独立子域反代（TLS、XFF、`/actuator` 限内网、管理端可加白名单） |
| `backup-db.sh` | `mysqldump --single-transaction` 压缩备份 + sha256 + 保留天数清理 |
| `../../Dockerfile` / `../../.dockerignore` | JDK21 构建 Fat JAR + JRE 运行镜像（非 root、healthcheck、`online` 默认） |
| `../../.gitlab-ci.yml` | GitLab CI（verify/package；待中台基座 runner 上线后启用） |

## 数据恢复（手工步骤，先确认目标库为空或已备份）

```bash
# 1) 校验备份
sha256sum -c platform_YYYYmmdd_HHMMSS.sql.gz.sha256
# 2) 建库/账号（DBA 执行）
# CREATE DATABASE platform CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
# 3) 导入（先小流量/维护窗口；导入完检查 Flyway 与行数）
gunzip -c platform_YYYYmmdd_HHMMSS.sql.gz | MYSQL_PWD="$MYSQL_PASSWORD" mysql -h "$DB_HOST" -P "${DB_PORT:-3306}" -u "$MYSQL_USER" "$DB_NAME"
# 4) 校验
mysql ... -e "SELECT COUNT(*) FROM flyway_schema_history; SELECT COUNT(*) FROM geo_region; SELECT COUNT(*) FROM geo_postal_code;"
```

> 安全：`prod.env`、备份文件、管理员密码、`PLATFORM_GEO_ISSUE_SECRET` 不入库、不进镜像、不写日志；
> 旧 `scripts/deploy-ubuntu.sh` 含弱默认口令，仅历史单机脚本，中台基座不要使用。

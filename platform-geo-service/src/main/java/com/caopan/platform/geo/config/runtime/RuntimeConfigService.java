package com.caopan.platform.geo.config.runtime;

import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import com.caopan.platform.geo.cache.GeoCacheProperties;
import com.caopan.platform.geo.cache.TieredCache;
import com.caopan.platform.geo.config.GeoAccessLogProperties;
import com.caopan.platform.geo.config.GeoAdminProperties;
import com.caopan.platform.geo.config.GeoAuthProperties;
import com.caopan.platform.geo.config.GeoReportProperties;
import com.caopan.platform.geo.entity.PlatformRuntimeConfig;
import com.caopan.platform.geo.entity.PlatformRuntimeConfigAudit;
import com.caopan.platform.geo.mapper.PlatformRuntimeConfigAuditMapper;
import com.caopan.platform.geo.mapper.PlatformRuntimeConfigMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 运行时配置：yml 默认 ∪ DB 覆盖，热生效。
 */
@Service
public class RuntimeConfigService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeConfigService.class);
    private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9._-]{2,127}$");

    private final EffectiveConfigRegistry registry;
    private final ConfigCrypto crypto;
    private final PlatformRuntimeConfigMapper configMapper;
    private final PlatformRuntimeConfigAuditMapper auditMapper;
    private final ConfigChangeBroadcaster broadcaster;

    private final Environment environment;
    private final GeoReportProperties reportDefaults;
    private final GeoAuthProperties authDefaults;
    private final GeoAccessLogProperties accessLogDefaults;
    private final GeoAdminProperties adminDefaults;
    private final GeoCacheProperties cacheDefaults;
    private final ObjectProvider<TieredCache> tieredCacheProvider;

    public RuntimeConfigService(
            EffectiveConfigRegistry registry,
            ConfigCrypto crypto,
            PlatformRuntimeConfigMapper configMapper,
            PlatformRuntimeConfigAuditMapper auditMapper,
            ConfigChangeBroadcaster broadcaster,
            Environment environment,
            GeoReportProperties reportDefaults,
            GeoAuthProperties authDefaults,
            GeoAccessLogProperties accessLogDefaults,
            GeoAdminProperties adminDefaults,
            GeoCacheProperties cacheDefaults,
            ObjectProvider<TieredCache> tieredCacheProvider) {
        this.registry = registry;
        this.crypto = crypto;
        this.configMapper = configMapper;
        this.auditMapper = auditMapper;
        this.broadcaster = broadcaster;
        this.environment = environment;
        this.reportDefaults = reportDefaults;
        this.authDefaults = authDefaults;
        this.accessLogDefaults = accessLogDefaults;
        this.adminDefaults = adminDefaults;
        this.cacheDefaults = cacheDefaults;
        this.tieredCacheProvider = tieredCacheProvider;
    }

    @PostConstruct
    public void init() {
        broadcaster.setOnRemoteChange(from -> {
            log.info("reload runtime config from remote instance {}", from);
            reloadFromDb();
        });
        reloadFromDb();
    }

    public synchronized void reloadFromDb() {
        Map<String, String> defaults = buildDefaults();
        Map<String, String> effective = new HashMap<>(defaults);
        Set<String> overridden = new HashSet<>();
        List<PlatformRuntimeConfig> rows;
        try {
            rows = configMapper.findAll();
        } catch (Exception e) {
            log.warn("platform_runtime_config unavailable, using yml defaults only: {}", e.getMessage());
            registry.replaceAll(effective, overridden);
            applyCacheSwitches();
            return;
        }
        if (rows != null) {
            for (PlatformRuntimeConfig row : rows) {
                ConfigDefinition def = ConfigDefinitions.find(row.getConfigKey()).orElse(null);
                boolean secret = def != null && def.secret()
                        || (row.getSecret() != null && row.getSecret() == 1);
                try {
                    String plain = crypto.decryptIfNeeded(row.getConfigValue(), secret);
                    if (plain != null) {
                        effective.put(row.getConfigKey(), plain);
                        overridden.add(row.getConfigKey());
                    }
                } catch (Exception e) {
                    log.error("skip broken config key={}: {}", row.getConfigKey(), e.getMessage());
                }
            }
        }
        registry.replaceAll(effective, overridden);
        log.info("runtime config loaded, keys={}, overridden={}", effective.size(), overridden.size());
        applyCacheSwitches();
    }

    /** L1 关闭时清空本机缓存，释放内存；开关本身由 EffectiveCacheSettings 即时生效。 */
    private void applyCacheSwitches() {
        TieredCache cache = tieredCacheProvider == null ? null : tieredCacheProvider.getIfAvailable();
        if (cache == null) {
            return;
        }
        boolean l1 = registry.getBool("platform.geo.cache.l1-enabled", true);
        boolean l2 = registry.getBool("platform.geo.cache.redis-enabled", true);
        if (!l1) {
            cache.invalidateLocalAll();
            log.info("cache switch applied: L1=off (local cleared), L2={}", l2 ? "on" : "off");
        } else {
            log.info("cache switch applied: L1=on, L2={}", l2 ? "on" : "off");
        }
    }

    public List<ConfigItemView> listAll() {
        return listGrouped().values().stream().flatMap(List::stream).toList();
    }

    public List<ConfigItemView> listGroup(String group) {
        Map<String, List<ConfigItemView>> all = listGrouped();
        return all.getOrDefault(group, List.of());
    }

    public Map<String, List<ConfigItemView>> listGrouped() {
        Map<String, List<ConfigItemView>> map = new LinkedHashMap<>();
        for (String g : ConfigDefinitions.groups()) {
            map.put(g, new ArrayList<>(ConfigDefinitions.byGroup(g).stream().map(this::toView).toList()));
        }
        // DB 中未在静态注册表的「自定义」配置
        try {
            List<PlatformRuntimeConfig> rows = configMapper.findAll();
            if (rows != null) {
                for (PlatformRuntimeConfig row : rows) {
                    if (row == null || !StringUtils.hasText(row.getConfigKey())) {
                        continue;
                    }
                    if (ConfigDefinitions.find(row.getConfigKey()).isPresent()) {
                        continue;
                    }
                    ConfigDefinition def = definitionFromRow(row);
                    String g = def.group();
                    map.computeIfAbsent(g, k -> new ArrayList<>()).add(toView(def, true));
                }
            }
        } catch (Exception e) {
            log.warn("list custom configs failed: {}", e.getMessage());
        }
        return map;
    }

    /**
     * 新增自定义配置（写入 DB；不在静态 ConfigDefinitions 中的键）。
     */
    @Transactional
    public void createCustom(CreateConfigRequest req, String updatedBy) {
        if (req == null || !StringUtils.hasText(req.key()) || !StringUtils.hasText(req.group())) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String key = req.key().trim();
        if (!KEY_PATTERN.matcher(key).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (ConfigDefinitions.find(key).isPresent()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        PlatformRuntimeConfig existing = configMapper.findByKey(key);
        if (existing != null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        ConfigValueType type = parseType(req.valueType());
        boolean secret = type == ConfigValueType.SECRET || Boolean.TRUE.equals(req.secret());
        String group = req.group().trim();
        String description = StringUtils.hasText(req.description()) ? req.description().trim() : key;
        String raw = req.value() == null ? "" : req.value();
        ConfigDefinition def = new ConfigDefinition(
                key, group, type, secret, true, true, description, null, null, null);
        String normalized = validateAndNormalize(def, raw);
        upsertOne(def, normalized, updatedBy);
        reloadFromDb();
        broadcaster.publish();
    }

    @Transactional
    public List<String> save(List<ConfigWriteItem> items, String updatedBy) {
        if (items == null || items.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        List<String> needRestart = new ArrayList<>();
        for (ConfigWriteItem item : items) {
            if (item == null || !StringUtils.hasText(item.key())) {
                continue;
            }
            ConfigDefinition def = resolveDefinition(item.key())
                    .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID));
            if (!def.writable()) {
                throw new BizException(ErrorCode.PARAM_INVALID);
            }
            String raw = item.value();
            if (raw == null) {
                continue;
            }
            if (def.secret() && raw.isEmpty()) {
                // empty secret = keep unchanged
                continue;
            }
            if (ConfigDefinitions.CLEAR_VALUE.equals(raw)) {
                resetOne(def, updatedBy);
                if (!def.hotReload()) {
                    needRestart.add(def.key());
                }
                continue;
            }
            String normalized = validateAndNormalize(def, raw);
            String current = registry.get(def.key());
            if (current == null) {
                current = buildDefaults().get(def.key());
            }
            // 与当前生效值相同则跳过，避免无变更写库/误标 DB 覆盖
            if (Objects.equals(normalized, current == null ? "" : current)) {
                continue;
            }
            upsertOne(def, normalized, updatedBy);
            if (!def.hotReload()) {
                needRestart.add(def.key());
            }
        }
        reloadFromDb();
        broadcaster.publish();
        return needRestart;
    }

    @Transactional
    public void reset(List<String> keys, String updatedBy) {
        if (keys == null || keys.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        for (String key : keys) {
            ConfigDefinition def = resolveDefinition(key)
                    .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID));
            resetOne(def, updatedBy);
        }
        reloadFromDb();
        broadcaster.publish();
    }

    private void resetOne(ConfigDefinition def, String updatedBy) {
        PlatformRuntimeConfig existing = configMapper.findByKey(def.key());
        String oldMasked = existing == null ? null : maskForAudit(def, safeDecrypt(existing));
        configMapper.deleteByKey(def.key());
        writeAudit(def.key(), oldMasked, null, "RESET", updatedBy);
    }

    private void upsertOne(ConfigDefinition def, String plain, String updatedBy) {
        if (def.secret() && !crypto.isCryptoReady() && crypto.isOnlineProfile()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        PlatformRuntimeConfig existing = configMapper.findByKey(def.key());
        String oldMasked = existing == null ? null : maskForAudit(def, safeDecrypt(existing));
        String stored = crypto.encryptIfNeeded(plain, def.secret());
        PlatformRuntimeConfig row = new PlatformRuntimeConfig();
        row.setConfigKey(def.key());
        row.setConfigValue(stored);
        row.setValueType(def.type().name());
        row.setConfigGroup(def.group());
        row.setSecret(def.secret() ? 1 : 0);
        row.setDescription(def.description());
        row.setUpdatedBy(updatedBy);
        row.setUpdatedAt(LocalDateTime.now());
        configMapper.upsert(row);
        writeAudit(def.key(), oldMasked, maskForAudit(def, plain), "UPSERT", updatedBy);
    }

    private String safeDecrypt(PlatformRuntimeConfig row) {
        try {
            return crypto.decryptIfNeeded(row.getConfigValue(), row.getSecret() != null && row.getSecret() == 1);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeAudit(String key, String oldV, String newV, String action, String by) {
        PlatformRuntimeConfigAudit a = new PlatformRuntimeConfigAudit();
        a.setConfigKey(key);
        a.setOldValue(oldV);
        a.setNewValue(newV);
        a.setAction(action);
        a.setUpdatedBy(by);
        a.setCreatedAt(LocalDateTime.now());
        try {
            auditMapper.insert(a);
        } catch (Exception e) {
            log.warn("config audit insert failed: {}", e.getMessage());
        }
    }

    private ConfigItemView toView(ConfigDefinition def) {
        return toView(def, false);
    }

    private ConfigItemView toView(ConfigDefinition def, boolean custom) {
        String effective = registry.get(def.key());
        if (effective == null) {
            effective = buildDefaults().get(def.key());
        }
        boolean overridden = registry.isOverridden(def.key());
        String display;
        boolean hasValue = StringUtils.hasText(effective);
        boolean masked = false;
        if (def.secret()) {
            masked = true;
            display = hasValue ? "******" : "";
        } else {
            display = effective == null ? "" : effective;
        }
        String source = custom ? "CUSTOM" : (overridden ? "DB" : "DEFAULT");
        return new ConfigItemView(
                def.key(), def.group(), def.type().name(), def.secret(), def.hotReload(), def.writable(),
                def.description(), def.min(), def.max(), def.enums(),
                display, hasValue, masked, overridden || custom,
                source, custom
        );
    }

    private Optional<ConfigDefinition> resolveDefinition(String key) {
        Optional<ConfigDefinition> builtIn = ConfigDefinitions.find(key);
        if (builtIn.isPresent()) {
            return builtIn;
        }
        PlatformRuntimeConfig row = configMapper.findByKey(key);
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(definitionFromRow(row));
    }

    private static ConfigDefinition definitionFromRow(PlatformRuntimeConfig row) {
        ConfigValueType type = parseType(row.getValueType());
        boolean secret = row.getSecret() != null && row.getSecret() == 1 || type == ConfigValueType.SECRET;
        String group = StringUtils.hasText(row.getConfigGroup()) ? row.getConfigGroup() : "custom";
        String desc = StringUtils.hasText(row.getDescription()) ? row.getDescription() : row.getConfigKey();
        return new ConfigDefinition(
                row.getConfigKey(), group, type, secret, true, true, desc, null, null, null);
    }

    private static ConfigValueType parseType(String raw) {
        if (!StringUtils.hasText(raw)) {
            return ConfigValueType.STRING;
        }
        try {
            return ConfigValueType.valueOf(raw.trim().toUpperCase());
        } catch (Exception e) {
            return ConfigValueType.STRING;
        }
    }

    private String validateAndNormalize(ConfigDefinition def, String raw) {
        String v = raw.trim();
        return switch (def.type()) {
            case BOOL -> {
                if (!"true".equalsIgnoreCase(v) && !"false".equalsIgnoreCase(v)) {
                    throw new BizException(ErrorCode.PARAM_INVALID);
                }
                yield Boolean.parseBoolean(v) ? "true" : "false";
            }
            case INT -> {
                int n = Integer.parseInt(v);
                checkRange(def, n);
                yield String.valueOf(n);
            }
            case LONG -> {
                long n = Long.parseLong(v);
                checkRange(def, n);
                yield String.valueOf(n);
            }
            case DOUBLE -> {
                double n = Double.parseDouble(v);
                if (!Double.isFinite(n)) {
                    throw new BizException(ErrorCode.PARAM_INVALID);
                }
                checkRange(def, n);
                yield String.valueOf(n);
            }
            case STRING, SECRET -> {
                if (def.enums() != null && !def.enums().isEmpty()
                        && def.enums().stream().noneMatch(e -> e.equalsIgnoreCase(v))) {
                    throw new BizException(ErrorCode.PARAM_INVALID);
                }
                yield v;
            }
        };
    }

    private static void checkRange(ConfigDefinition def, double n) {
        if (def.min() != null && n < def.min()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (def.max() != null && n > def.max()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    private static String maskForAudit(ConfigDefinition def, String plain) {
        if (plain == null) {
            return null;
        }
        if (def.secret()) {
            return StringUtils.hasText(plain) ? "******" : "";
        }
        return plain;
    }

    private Map<String, String> buildDefaults() {
        Map<String, String> m = new HashMap<>();
        m.put("platform.geo.report.geocode-provider", reportDefaults.normalizedProvider());
        m.put("platform.geo.report.google-api-key", Objects.toString(reportDefaults.googleApiKey(), ""));
        m.put("platform.geo.report.max-parent-distance-km", String.valueOf(reportDefaults.maxParentDistanceKm()));
        m.put("platform.geo.report.auto-create-enabled", String.valueOf(reportDefaults.autoCreateEnabled()));
        m.put("platform.geo.report.rate-limit-per-token-per-hour", String.valueOf(reportDefaults.rateLimitPerTokenPerHour()));
        m.put("platform.geo.report.nominatim-user-agent", Objects.toString(reportDefaults.nominatimUserAgent(), ""));

        // rate-limit Properties 位于 bootstrap，此处用 Environment 取 yml 默认
        m.put("platform.geo.rate-limit.enabled", env("platform.geo.rate-limit.enabled", "true"));
        m.put("platform.geo.rate-limit.trust-forwarded-headers",
                env("platform.geo.rate-limit.trust-forwarded-headers", "false"));
        m.put("platform.geo.rate-limit.fail-closed", env("platform.geo.rate-limit.fail-closed", "false"));
        m.put("platform.geo.rate-limit.default-interval-ms",
                env("platform.geo.rate-limit.default-interval-ms", "1000"));
        m.put("platform.geo.rate-limit.search-interval-ms",
                env("platform.geo.rate-limit.search-interval-ms", "1000"));
        m.put("platform.geo.rate-limit.tree-interval-ms",
                env("platform.geo.rate-limit.tree-interval-ms", "2000"));

        m.put("platform.geo.auth.enabled", String.valueOf(authDefaults.enabled()));
        m.put("platform.geo.auth.issue-secret", Objects.toString(authDefaults.issueSecret(), ""));
        m.put("platform.geo.auth.redis-token-sync-enabled", String.valueOf(authDefaults.redisTokenSyncEnabled()));
        m.put("platform.geo.auth.valid-ttl-days", String.valueOf(authDefaults.validTtlDays()));
        m.put("platform.geo.auth.issue-lock-key-prefix", authDefaults.issueLockKeyPrefix());
        m.put("platform.geo.auth.valid-key-prefix", authDefaults.validKeyPrefix());
        m.put("platform.geo.auth.issue-lock-seconds", String.valueOf(authDefaults.issueLockSeconds()));
        m.put("platform.geo.auth.issue-lock-retry-times", String.valueOf(authDefaults.issueLockRetryTimes()));
        m.put("platform.geo.auth.issue-lock-retry-ms", String.valueOf(authDefaults.issueLockRetryMs()));

        m.put("platform.geo.access-log.args-enabled", String.valueOf(accessLogDefaults.argsEnabled()));
        m.put("platform.geo.access-log.exception-enabled", String.valueOf(accessLogDefaults.exceptionEnabled()));
        m.put("platform.geo.access-log.stat-enabled", String.valueOf(accessLogDefaults.statEnabled()));
        m.put("platform.geo.access-log.params-max-length", String.valueOf(accessLogDefaults.paramsMaxLength()));

        m.put("platform.geo.admin.enabled", String.valueOf(adminDefaults.enabled()));
        m.put("platform.geo.admin.path-prefix", adminDefaults.normalizedPathPrefix());
        m.put("platform.geo.admin.secret", Objects.toString(adminDefaults.secret(), ""));
        m.put("platform.geo.admin.session-ttl-days", String.valueOf(adminDefaults.sessionTtlDays()));

        m.put("platform.geo.cache.redis-enabled", String.valueOf(cacheDefaults.redisEnabled()));
        m.put("platform.geo.cache.l1-enabled", String.valueOf(cacheDefaults.l1Enabled()));
        m.put("platform.geo.cache.l1-maximum-size", String.valueOf(cacheDefaults.l1MaximumSize()));
        m.put("platform.geo.cache.l1-ttl-minutes", String.valueOf(cacheDefaults.l1TtlMinutes()));
        m.put("platform.geo.cache.countries-ttl-hours", String.valueOf(cacheDefaults.countriesTtlHours()));
        m.put("platform.geo.cache.children-ttl-hours", String.valueOf(cacheDefaults.childrenTtlHours()));
        m.put("platform.geo.cache.path-ttl-hours", String.valueOf(cacheDefaults.pathTtlHours()));
        m.put("platform.geo.cache.region-ttl-hours", String.valueOf(cacheDefaults.regionTtlHours()));
        m.put("platform.geo.cache.tree-ttl-hours", String.valueOf(cacheDefaults.treeTtlHours()));
        m.put("platform.geo.cache.jitter-seconds", String.valueOf(cacheDefaults.jitterSeconds()));
        m.put("platform.geo.cache.negative-ttl-seconds", String.valueOf(cacheDefaults.negativeTtlSeconds()));
        m.put("platform.geo.cache.tree-max-rows", String.valueOf(cacheDefaults.treeMaxRows()));
        m.put("platform.geo.cache.tree-default-depth", String.valueOf(cacheDefaults.treeDefaultDepth()));
        m.put("platform.geo.cache.tree-country-max-depth", String.valueOf(cacheDefaults.treeCountryMaxDepth()));
        return m;
    }

    private String env(String key, String defaultValue) {
        return environment.getProperty(key, defaultValue);
    }

    @Schema(description = "运行时配置写入项（保存接口 items 的元素）")
    public record ConfigWriteItem(
            @Schema(description = "配置键（必填；缺失或空白的项会被跳过；须为已注册的静态键或 DB 中已有的自定义键）", example = "platform.geo.report.auto-create-enabled", requiredMode = Schema.RequiredMode.REQUIRED)
            String key,
            @Schema(description = "待写入的值（可选；为 null 时跳过该项；SECRET 类型传空字符串表示保持原值不变；传 __CLEAR__ 表示清除 DB 覆盖、恢复默认值）", example = "true")
            String value) {
    }

    @Schema(description = "新增自定义运行时配置请求（仅允许创建静态注册表之外的键）")
    public record CreateConfigRequest(
            @Schema(description = "配置键（必填；需匹配 ^[A-Za-z][A-Za-z0-9._-]{2,127}$，且不能与静态注册表或 DB 中已有键重复）", example = "platform.geo.custom.example", requiredMode = Schema.RequiredMode.REQUIRED)
            String key,
            @Schema(description = "配置分组（必填；用于管理端分组展示，如 custom）", example = "custom", requiredMode = Schema.RequiredMode.REQUIRED)
            String group,
            @Schema(description = "值类型（可选，默认 STRING）：STRING、BOOL、INT、LONG、DOUBLE、SECRET；未知值回退为 STRING", example = "STRING")
            String valueType,
            @Schema(description = "初始值（可选，默认空字符串；写入时按 valueType 校验格式与范围）", example = "hello")
            String value,
            @Schema(description = "配置项说明（可选；不传或空白时默认使用 key）", example = "示例自定义配置")
            String description,
            @Schema(description = "是否敏感配置（可选，默认 false；valueType=SECRET 时始终按敏感配置处理，读取时脱敏）", example = "false")
            Boolean secret) {
    }

    @Schema(description = "运行时配置项视图（当前生效值 + 元数据）")
    public record ConfigItemView(
            @Schema(description = "配置键", example = "platform.geo.report.max-parent-distance-km")
            String key,
            @Schema(description = "配置分组：report、rate-limit、auth、access-log、admin、cache 或自定义分组", example = "report")
            String group,
            @Schema(description = "值类型：STRING、BOOL、INT、LONG、DOUBLE、SECRET", example = "DOUBLE")
            String valueType,
            @Schema(description = "是否敏感配置：true 时 value 脱敏为 ******（无值则为空字符串），写入后加密存储", example = "false")
            boolean secret,
            @Schema(description = "是否支持热生效：true 修改后无需重启；false 需重启服务（只读项为 false）", example = "true")
            boolean hotReload,
            @Schema(description = "是否可写：false 为只读项（如 Redis key 前缀等由代码/配置固定的项）", example = "true")
            boolean writable,
            @Schema(description = "配置项中文说明", example = "上报父节点最大距离(km)")
            String description,
            @Schema(description = "数值下限（仅数值类型且配置了范围时非空）", example = "0.1")
            Double min,
            @Schema(description = "数值上限（仅数值类型且配置了范围时非空）", example = "500")
            Double max,
            @Schema(description = "可选枚举值列表（仅枚举型配置非空，元素为允许的取值）", example = "[\"nominatim\", \"google\"]")
            List<String> enums,
            @Schema(description = "当前生效值（secret=true 且有值时返回 ******；无值时返回空字符串）", example = "50")
            String value,
            @Schema(description = "当前是否已有生效值（生效值为非空字符串）", example = "true")
            boolean hasValue,
            @Schema(description = "当前展示值是否已脱敏（secret=true 时为 true）", example = "false")
            boolean masked,
            @Schema(description = "是否被 DB 覆盖或为自定义配置（true 表示非 yml 默认值）", example = "false")
            boolean overridden,
            @Schema(description = "配置来源：DEFAULT 使用 yml/代码默认值、DB 使用数据库覆盖、CUSTOM 数据库自定义配置", example = "DEFAULT")
            String source,
            @Schema(description = "是否为自定义配置（不在静态注册表中的 DB 扩展配置）", example = "false")
            boolean custom) {
    }
}

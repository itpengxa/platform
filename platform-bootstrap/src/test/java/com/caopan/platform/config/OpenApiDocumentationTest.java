package com.caopan.platform.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Swagger/OpenAPI 文档完整性契约测试（GEO-004 第五轮）：
 * 接口说明（summary/description）、参数说明、请求体说明、模型字段说明、中文业务分组 Tag 均不得缺失。
 * 以仓库快照 docs/geo/openapi.json 为对象（由运行期 /v3/api-docs 重新抓取；与线上一致）。
 */
class OpenApiDocumentationTest {

    /** 业务分组（@Tag.name）：用户侧 5 + 管理端 11；禁止回退为 *-controller 默认类名 tag。 */
    private static final Set<String> EXPECTED_TAGS = Set.of(
            "区划查询", "地理编码与反查", "邮政编码", "缺省上报", "令牌签发",
            "管理端-认证", "管理端-管理员账号", "管理端-接入客户端", "管理端-访问令牌",
            "管理端-区划管理", "管理端-L5 街道管理", "管理端-缺省上报审核",
            "管理端-缓存运维", "管理端-运行配置", "管理端-调用统计", "管理端-操作日志");

    @Test
    void everyOperationAndFieldHasChineseDocumentation() throws Exception {
        Path root = locateRepoRoot();
        JsonNode doc;
        try (var in = Files.newInputStream(root.resolve("docs/geo/openapi.json"))) {
            doc = new ObjectMapper().readTree(in);
        }

        assertTrue(doc.path("info").path("description").asText().length() > 30,
                "OpenAPI info.description 应说明分组/鉴权/统一响应");
        JsonNode paths = doc.path("paths");
        assertEquals(51, paths.size(), "聚合 OpenAPI 应保留 51 paths（API 10 + Admin 41）");

        Map<String, Integer> tagUsage = new LinkedHashMap<>();
        Map<String, List<String>> undocumented = new LinkedHashMap<>();
        int opCount = 0;
        int paramCount = 0;
        int bodyCount = 0;

        Iterator<Map.Entry<String, JsonNode>> pathIt = paths.fields();
        while (pathIt.hasNext()) {
            Map.Entry<String, JsonNode> pe = pathIt.next();
            Iterator<Map.Entry<String, JsonNode>> opIt = pe.getValue().fields();
            while (opIt.hasNext()) {
                Map.Entry<String, JsonNode> oe = opIt.next();
                String method = oe.getKey().toUpperCase();
                JsonNode op = oe.getValue();
                if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS").contains(method)) {
                    continue;
                }
                opCount++;
                String where = method + " " + pe.getKey();
                List<String> issues = new ArrayList<>();
                if (op.path("summary").asText("").isBlank()) {
                    issues.add("summary");
                }
                if (op.path("description").asText("").isBlank()) {
                    issues.add("description");
                }
                JsonNode tags = op.path("tags");
                if (!tags.isArray() || tags.isEmpty()) {
                    issues.add("tags");
                } else {
                    for (JsonNode t : tags) {
                        String name = t.asText();
                        tagUsage.merge(name, 1, Integer::sum);
                        if (name.endsWith("-controller") || !EXPECTED_TAGS.contains(name)) {
                            issues.add("tag=" + name);
                        }
                    }
                }
                for (JsonNode p : op.path("parameters")) {
                    paramCount++;
                    if (p.path("description").asText("").isBlank()) {
                        issues.add("param=" + p.path("name").asText());
                    }
                }
                if (op.has("requestBody")) {
                    bodyCount++;
                    if (op.path("requestBody").path("description").asText("").isBlank()) {
                        issues.add("requestBody");
                    }
                }
                if (!issues.isEmpty()) {
                    undocumented.put(where, issues);
                }
            }
        }
        assertEquals(55, opCount, "应覆盖 55 个接口操作（51 paths，部分 path 含 GET+POST/PUT）");
        assertTrue(paramCount > 40, "参数应带说明，实际参数数=" + paramCount);
        assertTrue(bodyCount > 0, "应存在请求体接口");
        assertTrue(undocumented.isEmpty(), "以下接口缺少 Swagger 说明: " + undocumented);
        assertEquals(EXPECTED_TAGS, new TreeSet<>(tagUsage.keySet()),
                "接口 Tag 应为业务中文分组且无默认 controller 名: " + tagUsage);

        // ---- Schema：每个模型有说明、每个字段有说明（Result*/PageResult* 泛型包装允许无类级说明，但字段必须有） ----
        JsonNode schemas = doc.path("components").path("schemas");
        assertTrue(schemas.size() >= 70, "schema 数量=" + schemas.size());
        List<String> badSchema = new ArrayList<>();
        List<String> badField = new ArrayList<>();
        int propertyCount = 0;
        Set<String> warnedWrapperTypes = new TreeSet<>();
        Iterator<Map.Entry<String, JsonNode>> schemaIt = schemas.fields();
        while (schemaIt.hasNext()) {
            Map.Entry<String, JsonNode> se = schemaIt.next();
            String schemaName = se.getKey();
            JsonNode schema = se.getValue();
            boolean wrapper = schemaName.startsWith("Result") || schemaName.startsWith("PageResult");
            if (!wrapper && schema.path("description").asText("").isBlank()) {
                badSchema.add(schemaName);
            }
            if (wrapper && schema.path("description").asText("").isBlank()) {
                warnedWrapperTypes.add(schemaName);
            }
            JsonNode props = schema.path("properties");
            Iterator<Map.Entry<String, JsonNode>> propIt = props.fields();
            while (propIt.hasNext()) {
                Map.Entry<String, JsonNode> pe = propIt.next();
                propertyCount++;
                if (pe.getValue().path("description").asText("").isBlank()) {
                    badField.add(schemaName + "." + pe.getKey());
                }
            }
        }
        assertTrue(propertyCount >= 350, "schema 字段总数=" + propertyCount);
        assertTrue(badSchema.isEmpty(), "缺少类级说明的 Schema: " + badSchema);
        assertTrue(badField.isEmpty(), "缺少字段说明的字段: " + badField);
        assertFalse(warnedWrapperTypes.size() > 70, "Result/PageResult 包装 schema 不应泛滥");

        // 关键用户侧字段说明抽查（防止“有说明但含糊/漏字段”）
        JsonNode postal = schemas.path("PostalCodeVO").path("properties");
        for (String f : new String[]{"postalCode", "cityName", "provinceName", "admin2Name", "regionId", "source"}) {
            assertFalse(postal.path(f).path("description").asText("").isBlank(), "PostalCodeVO." + f + " 缺少说明");
        }
        JsonNode ip = schemas.path("IpLocationVO").path("properties");
        for (String f : new String[]{"ip", "latitude", "longitude", "countryCode", "displayName", "address",
                "postalCode", "postcodes", "reverseSource", "source"}) {
            assertFalse(ip.path(f).path("description").asText("").isBlank(), "IpLocationVO." + f + " 缺少说明");
        }
        JsonNode result = schemas.path("ResultIpLocationVO").path("properties");
        for (String f : new String[]{"code", "message", "data"}) {
            assertFalse(result.path(f).path("description").asText("").isBlank(), "Result." + f + " 缺少说明");
        }
    }

    private static Path locateRepoRoot() {
        Path p = Paths.get("").toAbsolutePath();
        while (p != null) {
            if (Files.exists(p.resolve("docs/geo/openapi.json"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录（docs/geo/openapi.json）；cwd=" + Paths.get("").toAbsolutePath());
    }
}

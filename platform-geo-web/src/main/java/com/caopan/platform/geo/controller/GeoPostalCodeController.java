package com.caopan.platform.geo.controller;

import com.caopan.platform.api.GeoApiPaths;
import com.caopan.platform.api.annotation.GeoApi;
import com.caopan.platform.api.service.GeoService;
import com.caopan.platform.api.vo.PostalCodeVO;
import com.caopan.platform.common.api.Result;
import com.caopan.platform.common.exception.BizException;
import com.caopan.platform.common.exception.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 邮政编码查询控制器（GEO-003 / platform-geo-web）。
 * <p>按「国家 + 城市名」或「区划节点 ID」返回邮政编码列表；一个城市/省级单位可对应多个邮编。
 * 走 {@code /api/geo/v1/**} 的 IP 限流与 DB Token 鉴权切面，与区划查询一致。</p>
 */
@GeoApi
@RestController
@RequestMapping(GeoApiPaths.GEO_V1)
@Tag(name = "邮政编码", description = "按国家+城市或区划节点查询邮政编码（含 admin2 城市/县、区划继承与兜底）")
public class GeoPostalCodeController {

    private final GeoService geoService;

    /**
     * 注入依赖构造。
     *
     * @param geoService 行政区划服务（含邮编查询）
     */
    public GeoPostalCodeController(GeoService geoService) {
        this.geoService = geoService;
    }

    /**
     * 按「国家 + 城市名」或「区划节点」查询邮政编码。
     * <p>city 与 regionId 至少传一个：<br>
     * - city：城市/坊社/省州名，支持去音调与行政前缀（如 {@code Hà Nội} / {@code Hanoi} / {@code Thành phố Hà Nội}）；<br>
     * - regionId：命中的区划节点 ID（L1 全国 / L2 全省 / L3 本节点 / L4、L5 继承 L3 邮编）。</p>
     *
     * @param countryCode 国家 ISO2 编码（必填）
     * @param city        城市名（可空；与 regionId 至少传一个）
     * @param regionId    区划节点 ID（可空；与 city 至少传一个）
     * @param limit       返回条数上限 1~100，缺省 20
     * @return 统一包装的邮编列表
     */
    @GetMapping(GeoApiPaths.POSTAL_CODES_SUFFIX)
    @Operation(summary = "查询邮政编码",
            description = "按「国家 + 城市名」或「区划节点 ID」查询邮政编码列表；city 与 regionId 至少传一个，countryCode 必填（ISO2）。"
                    + "city：城市/省州/县名，支持去音调与行政前缀（Hà Nội / Hanoi / Thành phố Hà Nội；ID 的 Kota/Kabupaten/Provinsi）；"
                    + "IN/ID 按 admin2 城市/县优先（Mumbai、Kota Bandung、Kota Denpasar、Kota Surabaya）。"
                    + "regionId：L1 全国/L2 省/L3 市县的直绑或子树聚合/L4、L5 继承父级邮编（如 CN 街道继承区县、VN L4 继承城市）。"
                    + "limit 1~100、缺省 20；按相关度+邮编升序返回，PostalCodeVO 含 admin2Name 便于核对；"
                    + "参数缺失/非法返回 PARAM_INVALID；该国家/城市无数据时返回空列表（非错误）。")
    public Result<List<PostalCodeVO>> lookup(
            @Parameter(description = "国家 ISO2 编码（必填，两位字母）", example = "CN")
            @RequestParam String countryCode,
            @Parameter(description = "城市/省州名（可空；与 regionId 至少一个；支持去音调及行政前缀）", example = "Hà Nội")
            @RequestParam(required = false) String city,
            @Parameter(description = "区划节点 ID（可空；与 city 至少一个，>0）", example = "30165578")
            @RequestParam(required = false) Long regionId,
            @Parameter(description = "返回条数上限 1~100（缺省 20）", example = "20")
            @RequestParam(required = false, defaultValue = "20") Integer limit) {
        if (!StringUtils.hasText(countryCode)) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        boolean hasCity = StringUtils.hasText(city);
        boolean hasRegion = regionId != null && regionId > 0;
        if (!hasCity && !hasRegion) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (regionId != null && regionId <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        return Result.ok(geoService.lookupPostalCodes(countryCode, city, regionId, limit));
    }
}

package com.caopan.platform.geo.service.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostalCodeNormalizer 单测：规则须与 scripts/geo/30_import_postal_codes.py::norm_name 一致。
 */
class PostalCodeNormalizerTest {

    @Test
    void normalize_vietnameseNames_stripsDiacriticsAndAdminPrefixes() {
        assertEquals("hanoi", PostalCodeNormalizer.normalize("Thành phố Hà Nội"));
        assertEquals("hanoi", PostalCodeNormalizer.normalize("Hà Nội"));
        assertEquals("hanoi", PostalCodeNormalizer.normalize("  TP. Hà Nội  "));
        assertEquals("badinh", PostalCodeNormalizer.normalize("Phường Ba Đình"));
        assertEquals("badinh", PostalCodeNormalizer.normalize("Ba Đình"));
        assertEquals("bache", PostalCodeNormalizer.normalize("Xã Ba Chẽ"));
        assertEquals("hochiminh", PostalCodeNormalizer.normalize("Thành phố Hồ Chí Minh"));
        assertEquals("hoankiem", PostalCodeNormalizer.normalize("Quận Hoàn Kiếm"));
        assertEquals("phuquoc", PostalCodeNormalizer.normalize("Đặc khu Phú Quốc"));
        assertEquals("dalat", PostalCodeNormalizer.normalize("Đà Lạt"));
        assertEquals("quangnam", PostalCodeNormalizer.normalize("Tỉnh Quảng Nam"));
        assertEquals("quangnam", PostalCodeNormalizer.normalize("Quảng Nam"));
    }

    @Test
    void normalize_indonesianAdminPrefixes() {
        assertEquals("bandung", PostalCodeNormalizer.normalize("Kota Bandung"));
        assertEquals("badung", PostalCodeNormalizer.normalize("Kabupaten Badung"));
        assertEquals("jakartaselatan", PostalCodeNormalizer.normalize("Kota Administrasi Jakarta Selatan"));
        assertEquals("medan", PostalCodeNormalizer.normalize("Kota Medan"));
        assertEquals("bali", PostalCodeNormalizer.normalize("Provinsi Bali"));
        assertEquals("jawatimur", PostalCodeNormalizer.normalize("Provinsi Jawa Timur"));
        // 普通地名不被误删
        assertEquals("kotabaru", PostalCodeNormalizer.normalize("Kotabaru"));
    }

    @Test
    void normalize_latinAndUnicodeNames() {
        assertEquals("newyork", PostalCodeNormalizer.normalize("New York"));
        assertEquals("stlouis", PostalCodeNormalizer.normalize("St. Louis"));
        assertEquals("sanktpeterburg", PostalCodeNormalizer.normalize("Sankt-Peterburg"));
        assertEquals("zurich", PostalCodeNormalizer.normalize("Zürich"));
        assertEquals("malaga", PostalCodeNormalizer.normalize("Málaga"));
        assertEquals("seoul", PostalCodeNormalizer.normalize("Seoul"));
        // 非拉丁文字保留（韩文/俄文），供 GeoNames 多语种地名检索；
        // 韩文经 NFD 会拆分为字母，归一化保持内部一致即可（查询与入库用同一规则）
        String ko = PostalCodeNormalizer.normalize("서구");
        assertFalse(ko.isEmpty());
        assertEquals(ko, PostalCodeNormalizer.normalize("서구"));
        // 去组合音标对西里尔同样生效（й → и）；查询侧与入库侧规则一致，仍可命中
        assertEquals("маикоп", PostalCodeNormalizer.normalize("Майкоп"));
        assertEquals("", PostalCodeNormalizer.normalize("   "));
        assertEquals("", PostalCodeNormalizer.normalize(null));
    }

    @Test
    void queryVariants_citySuffixProducesAltKey() {
        assertEquals(List.of("hochiminhcity", "hochiminh"),
                PostalCodeNormalizer.queryVariants("Ho Chi Minh City"));
        assertEquals(List.of("hochiminhcity", "hochiminh"),
                PostalCodeNormalizer.queryVariants("Hồ Chí Minh City"));
        assertEquals(List.of("newyorkcity", "newyork"),
                PostalCodeNormalizer.queryVariants("New York City"));
        assertEquals(List.of("hanoi"), PostalCodeNormalizer.queryVariants("TP. Hà Nội"));
        assertEquals(List.of("newyork"), PostalCodeNormalizer.queryVariants("New York"));
        assertTrue(PostalCodeNormalizer.queryVariants("...").isEmpty());
    }
}

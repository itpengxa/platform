package com.caopan.platform.geo.service.support;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 邮政编码查询的姓名归一化工具（GEO-003）。
 * <p>目标：让「Hà Nội / Ha Noi / Hanoi / Thành phố Hà Nội / TP. Hà Nội」等输入
 * 命中同一条归一化键；同时保留韩文、俄文、日文等非拉丁文字。</p>
 * <p>规则（必须与 {@code scripts/geo/30_import_postal_codes.py::norm_name} 完全一致，
 * 改一处请同步另一处）：</p>
 * <ol>
 *   <li>NFKC 归一 + trim + 小写；特殊拉丁字母折叠（đ→d、ø→o、ß→ss 等）</li>
 *   <li>NFD 分解并去掉组合音标（去音调）</li>
 *   <li>非字母/数字字符（含标点、空白）归一为空格并压缩</li>
 *   <li>去掉一次前导行政前缀（越南 thanh pho/tinh/phuong/xa/...；印尼 kota administrasi/kota/kabupaten/kecamatan/kelurahan/provinsi）</li>
 *   <li>去掉全部空格，得到检索键</li>
 * </ol>
 * <p>例如：{@code "Thành phố Hà Nội" → "hanoi"}、{@code "Phường Ba Đình" → "badinh"}、
 * {@code "Xã Ba Chẽ" → "bache"}、{@code "Ho Chi Minh City" → "hochiminhcity"}
 * （查询侧另生成备选键 "hochiminh"）。</p>
 */
public final class PostalCodeNormalizer {

    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern TRAILING_CITY = Pattern.compile("(?i)(^|\\s)city\\s*$");

    private static final String[] ADMIN_PREFIXES = {
            "thanh pho ", "tinh ", "phuong ", "xa ", "quan ",
            "huyen ", "thi tran ", "dac khu ", "tp ",
            "kota administrasi ", "kota adm. ", "kota ", "kabupaten ",
            "kecamatan ", "kelurahan ", "provinsi "
    };

    private PostalCodeNormalizer() {
    }

    /**
     * 归一化名称/查询词。
     *
     * @param raw 原始名称（可空）
     * @return 归一化检索键；空输入或全为标点时返回空串
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
        s = foldSpecial(s);
        s = Normalizer.normalize(s, Normalizer.Form.NFD);
        s = COMBINING_MARKS.matcher(s).replaceAll("");
        s = NON_WORD.matcher(s).replaceAll(" ");
        s = SPACES.matcher(s).replaceAll(" ").trim();
        for (String prefix : ADMIN_PREFIXES) {
            if (s.startsWith(prefix) && s.length() - prefix.length() >= 2) {
                s = s.substring(prefix.length()).trim();
                break;
            }
        }
        return s.replace(" ", "");
    }

    /**
     * 生成查询归一化键列表：主键 + 可选备选键。
     * <p>备选键仅用于尾部带 "city" 的输入（如 "Ho Chi Minh City" → 主键 "hochiminhcity"、
     * 备选 "hochiminh"），便于同时命中城市精确匹配与省级匹配。</p>
     *
     * @param raw 原始查询词
     * @return 去重后的非空键列表（主键在前）；无有效键时返回空列表
     */
    public static List<String> queryVariants(String raw) {
        String base = normalize(raw);
        if (base.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> variants = new ArrayList<>(2);
        variants.add(base);
        if (raw != null && TRAILING_CITY.matcher(raw.trim()).find()) {
            String withoutCity = TRAILING_CITY.matcher(raw.trim()).replaceFirst("").trim();
            String alt = normalize(withoutCity);
            if (!alt.isEmpty() && !alt.equals(base)) {
                variants.add(alt);
            }
        }
        return variants;
    }

    /** 常见非分解拉丁字母折叠（小写输入）。 */
    private static String foldSpecial(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case 'đ', 'ð' -> sb.append('d');
                case 'ø' -> sb.append('o');
                case 'ł' -> sb.append('l');
                case 'ß' -> sb.append("ss");
                case 'æ' -> sb.append("ae");
                case 'œ' -> sb.append("oe");
                case 'þ' -> sb.append("th");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}

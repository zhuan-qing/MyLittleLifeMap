package com.hc.lifemap.stats.service;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.stats.cache.LightupCache;
import com.hc.lifemap.stats.client.PlaceClient;
import com.hc.lifemap.stats.dto.RegionLightup;
import com.hc.lifemap.stats.dto.RegionPageResponse;
import com.hc.lifemap.stats.dto.StatsSnapshot;
import com.hc.lifemap.stats.dto.StatsSummary;
import com.hc.lifemap.stats.exception.StatsDependencyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 省市点亮聚合：把 place 的逐条地点压成省、市两级计数。
 *
 * <p><b>不落库</b>：点亮是查询结果，不是状态（dev_doc §1）。这里没有 Mapper，
 * 也没有「点亮表」——数据源永远只有 place 的实时接口。</p>
 *
 * <p><b>口径</b>：省 = {@code left(adcode,2) + "0000"}，市 = {@code left(adcode,4) + "00"}；
 * 一次遍历同时出两级，用 {@link TreeMap} 顺手把输出按 adcode 排好序。计数单位是
 * **地点条数**而不是 adcode 去重数——同城三个区算三笔，这才符合「杭州去了 3 次」的直觉。</p>
 *
 * <p><b>没有 adcode 的记录</b>：不参与点亮（跳过），但计入 {@code placeCount}。
 * 统计卡的「去过几个地方」是地点总数，不能因为人没补 adcode 就把他去过的地方删掉。</p>
 */
@Service
public class StatsService {

    private static final Logger log = LoggerFactory.getLogger(StatsService.class);

    /** 一页 2000 条：全国区县也就三千出头，地点记录量级更小，通常一页就够。 */
    private static final int PAGE_SIZE = 2000;

    /**
     * 翻页上限（10 万条）。不是容量限制，是防死循环：万一 place 的 total 与实际行数不一致，
     * 没有这个上限就会一直问下去，把两个服务都拖住。
     */
    private static final int MAX_PAGES = 50;

    private static final String PROVINCE_SUFFIX = "0000";
    private static final String CITY_SUFFIX = "00";

    private final PlaceClient placeClient;
    private final LightupCache cache;

    public StatsService(PlaceClient placeClient, LightupCache cache) {
        this.placeClient = placeClient;
        this.cache = cache;
    }

    /**
     * 点亮结果的唯一入口：先问缓存，未命中才去 place 拉一遍并回填。
     *
     * <p>省、市、总数必须来自同一趟读取：分成三次请求，用户中途新增一个地点，
     * 就会出现「点亮 6 个、总计 7 个」的自相矛盾。缓存里存的就是这一整份快照，
     * 所以 {@code /lightup} 与 {@code /summary} 天然同源。</p>
     */
    public StatsSnapshot snapshot() {
        Optional<StatsSnapshot> cached = cache.get();
        if (cached.isPresent()) {
            log.debug("点亮结果命中缓存 provinces={} cities={}",
                    cached.get().provinces().size(), cached.get().cities().size());
            return cached.get();
        }

        StatsSnapshot fresh = loadFromPlace();
        cache.put(fresh);
        return fresh;
    }

    /**
     * 首页三张统计卡。
     *
     * <p>直接读同一份快照，不再单独发请求：三个数只要有一次独立取数，就会出现
     * 「点亮 6 个、总计 7 个」这种自相矛盾——用户只会在心里给这个应用打个叉。</p>
     */
    public StatsSummary summary() {
        return StatsSummary.from(snapshot());
    }

    /** 真正的取数与聚合；只在缓存未命中时执行（正常情况下 5 分钟一次）。 */
    private StatsSnapshot loadFromPlace() {
        List<RegionPageResponse.Region> rows = new ArrayList<>();
        long total = 0;
        int pages = 0;

        for (int page = 1; page <= MAX_PAGES; page++) {
            RegionPageResponse data = fetch(page);
            if (data == null) {
                break;
            }
            pages++;
            total = data.total();
            if (data.isEmpty()) {
                break;
            }
            rows.addAll(data.regions());
            if (rows.size() >= total) {
                break;
            }
        }

        StatsSnapshot snapshot = aggregate(rows, toInt(total));
        log.info("点亮聚合完成 pages={} rows={} provinces={} cities={} placeCount={}",
                pages, rows.size(), snapshot.provinces().size(), snapshot.cities().size(),
                snapshot.placeCount());
        return snapshot;
    }

    /** 调一页；业务码不是 0 说明 place 明确拒绝了（参数写错、内部错误），别当成空数据继续算。 */
    private RegionPageResponse fetch(int page) {
        ApiResponse<RegionPageResponse> response = placeClient.regions(page, PAGE_SIZE);
        if (response == null) {
            throw new StatsDependencyException("地点服务返回空响应");
        }
        if (response.code() != ErrorCode.OK.code()) {
            throw new StatsDependencyException("地点服务返回错误：" + response.message());
        }
        return response.data();
    }

    /**
     * 一次遍历同时出省市两级。
     *
     * @param placeCount 有效地点总数，含 adcode 为 null 的记录——由 place 的 total 给，
     *                   不从 {@code rows} 推（rows 可能只拉了前几页）
     */
    private StatsSnapshot aggregate(List<RegionPageResponse.Region> rows, int placeCount) {
        Map<String, Integer> provinceCounts = new TreeMap<>();
        Map<String, Integer> cityCounts = new TreeMap<>();
        Map<String, String> provinceNames = new HashMap<>();
        Map<String, String> cityNames = new HashMap<>();
        // B3：最近一次到访。null 表示"这条记录的日期没拿到"（旧版 place 不返回该字段），
        // 不能拿它去和日期比大小，否则整列会被一条 null 记录拖成 null。
        Map<String, LocalDate> provinceLast = new HashMap<>();
        Map<String, LocalDate> cityLast = new HashMap<>();

        for (RegionPageResponse.Region row : rows) {
            String adcode = row.adcode();
            // null 或非 6 位数字：点亮不了，但已经在 placeCount 里算过，这里只跳过聚合
            if (!isAdcode(adcode)) {
                continue;
            }

            String provinceCode = adcode.substring(0, 2) + PROVINCE_SUFFIX;
            String cityCode = adcode.substring(0, 4) + CITY_SUFFIX;

            provinceCounts.merge(provinceCode, 1, Integer::sum);
            cityCounts.merge(cityCode, 1, Integer::sum);
            rememberName(provinceNames, provinceCode, row.province());
            rememberName(cityNames, cityCode, row.city());
            rememberLast(provinceLast, provinceCode, row.visitedOn());
            rememberLast(cityLast, cityCode, row.visitedOn());
        }

        return new StatsSnapshot(toLightups(provinceCounts, provinceNames, provinceLast),
                toLightups(cityCounts, cityNames, cityLast), placeCount);
    }

    /**
     * 记住最大的日期（B3）。
     *
     * <p>null 直接跳过：place 是老版本时不返回这个字段，把它当成"很早"或者"今天"都是错，
     * 只能当"这条没贡献信息"。全部记录都没有日期时，结果自然是 null，前端据此留空。</p>
     */
    private static void rememberLast(Map<String, LocalDate> last, String code, LocalDate visitedOn) {
        if (visitedOn == null) {
            return;
        }
        LocalDate prev = last.get(code);
        if (prev == null || visitedOn.isAfter(prev)) {
            last.put(code, visitedOn);
        }
    }

    /**
     * 名称以「非空者优先」记住：同一省市的多条记录里，先到的是 null 就用 adcode 兜底，
     * 后面的真实名称会覆盖它；反过来则不会用 null 覆盖已有名称。
     */
    private static void rememberName(Map<String, String> names, String code, String name) {
        if (StringUtils.hasText(name)) {
            names.put(code, name.trim());
        } else {
            names.putIfAbsent(code, code);
        }
    }

    /** TreeMap 已经排好序，这里只做结构转换。 */
    private static List<RegionLightup> toLightups(Map<String, Integer> counts,
                                                  Map<String, String> names,
                                                  Map<String, LocalDate> last) {
        List<RegionLightup> lightups = new ArrayList<>(counts.size());
        counts.forEach((code, count) -> lightups.add(new RegionLightup(
                code, names.getOrDefault(code, code), count, last.get(code))));
        return List.copyOf(lightups);
    }

    /** CHAR(6) 加库里的 CHECK 约束保证 6 位数字；这里仍校验一遍，跨服务的入参不该当自己人。 */
    private static boolean isAdcode(String adcode) {
        return adcode != null && adcode.length() == 6 && adcode.chars().allMatch(Character::isDigit);
    }

    private static int toInt(long value) {
        return (int) Math.min(value, Integer.MAX_VALUE);
    }
}

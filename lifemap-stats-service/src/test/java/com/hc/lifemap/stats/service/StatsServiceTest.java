package com.hc.lifemap.stats.service;

import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.stats.cache.LightupCache;
import com.hc.lifemap.stats.client.PlaceClient;
import com.hc.lifemap.stats.dto.RegionLightup;
import com.hc.lifemap.stats.dto.RegionPageResponse;
import com.hc.lifemap.stats.dto.RegionPageResponse.Region;
import com.hc.lifemap.stats.dto.StatsSnapshot;
import com.hc.lifemap.stats.dto.StatsSummary;
import com.hc.lifemap.stats.exception.StatsDependencyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 聚合口径的验收集：不起 Spring、不连库，只验「怎么数」。
 *
 * <p>口径一旦数错，前端看到的颜色深浅全错，而且很难在页面上发现——所以这里断言的是
 * 具体的省/市/数字，不是「不抛异常」。</p>
 */
class StatsServiceTest {

    private final PlaceClient placeClient = mock(PlaceClient.class);
    private final LightupCache cache = mock(LightupCache.class);
    private final StatsService statsService = new StatsService(placeClient, cache);

    /** 默认当成「缓存未命中」：Mockito 对 Optional 返回类型默认给 null，不 stub 会直接 NPE。 */
    @BeforeEach
    void cacheMissByDefault() {
        when(cache.get()).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("缓存命中：不碰 place，直接用缓存里的快照")
    void shouldUseCachedSnapshot() {
        StatsSnapshot cached = new StatsSnapshot(
                List.of(new RegionLightup("330000", "浙江省", 4, null)),
                List.of(new RegionLightup("330100", "杭州市", 3, null), new RegionLightup("330200", "宁波市", 1, null)),
                4);
        when(cache.get()).thenReturn(Optional.of(cached));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot).isSameAs(cached);
        verifyNoInteractions(placeClient);
    }

    @Test
    @DisplayName("缓存未命中：算完回填一次，下一次才有得命中")
    void shouldFillCacheAfterMiss() {
        givenPages(Map.of(1, page(1, region("330106", "浙江省", "杭州市"))));

        statsService.snapshot();

        verify(cache).put(any(StatsSnapshot.class));
    }

    @Test
    @DisplayName("summary 与 lightup 读同一份快照：三个数与点亮视图不会打架")
    void summaryShouldAgreeWithLightup() {
        givenPages(Map.of(1, page(4,
                region("330106", "浙江省", "杭州市"),
                region("330108", "浙江省", "杭州市"),
                region("330110", "浙江省", "杭州市"),
                region("330203", "浙江省", "宁波市"))));

        StatsSnapshot snapshot = statsService.snapshot();
        StatsSummary summary = statsService.summary();

        assertThat(summary.provinceCount()).isEqualTo(snapshot.provinces().size()).isEqualTo(1);
        assertThat(summary.cityCount()).isEqualTo(snapshot.cities().size()).isEqualTo(2);
        assertThat(summary.placeCount()).isEqualTo(snapshot.placeCount()).isEqualTo(4);
        assertThat(summary.provinceCount()).isLessThanOrEqualTo(summary.cityCount());
    }

    @Test
    @DisplayName("3 条杭州 + 1 条宁波：浙江省 4、杭州市 3、宁波市 1，同城不同区归并")
    void shouldAggregateProvincesAndCities() {
        givenPages(Map.of(1, page(4,
                region("330106", "浙江省", "杭州市"),
                region("330108", "浙江省", "杭州市"),
                region("330110", "浙江省", "杭州市"),
                region("330203", "浙江省", "宁波市"))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).containsExactly(new RegionLightup("330000", "浙江省", 4, null));
        assertThat(snapshot.cities()).containsExactly(
                new RegionLightup("330100", "杭州市", 3, null),
                new RegionLightup("330200", "宁波市", 1, null));
        assertThat(snapshot.placeCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("adcode 为 null 的记录跳过聚合，但仍计入 placeCount")
    void shouldSkipNullAdcodeButKeepItInPlaceCount() {
        givenPages(Map.of(1, page(2,
                region(null, null, null),
                region("330106", "浙江省", "杭州市"))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).containsExactly(new RegionLightup("330000", "浙江省", 1, null));
        assertThat(snapshot.placeCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("一条记录都没有：两级列表为空、placeCount 为 0，不抛异常")
    void shouldHandleEmptyDatabase() {
        givenPages(Map.of(1, page(0)));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).isEmpty();
        assertThat(snapshot.cities()).isEmpty();
        assertThat(snapshot.placeCount()).isZero();
    }

    @Test
    @DisplayName("超过一页时继续翻页，直到拿满 total")
    void shouldWalkAllPages() {
        givenPages(Map.of(
                1, page(3, region("330106", "浙江省", "杭州市"), region("330108", "浙江省", "杭州市")),
                2, page(3, region("110108", "北京市", "北京市"))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.placeCount()).isEqualTo(3);
        assertThat(snapshot.provinces()).containsExactly(
                new RegionLightup("110000", "北京市", 1, null),
                new RegionLightup("330000", "浙江省", 2, null));
        assertThat(snapshot.cities()).hasSize(2);
    }

    @Test
    @DisplayName("省名为空时先用 adcode 兜底，后面的真实名称覆盖兜底值")
    void shouldFallbackToAdcodeThenBeOverridden() {
        givenPages(Map.of(1, page(2,
                region("330106", null, null),
                region("330108", "浙江省", "杭州市"))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).containsExactly(new RegionLightup("330000", "浙江省", 2, null));
        assertThat(snapshot.cities()).containsExactly(new RegionLightup("330100", "杭州市", 2, null));
    }

    @Test
    @DisplayName("place 返回业务错误：抛依赖异常，不静默当成空数据")
    void shouldFailOnBusinessError() {
        when(placeClient.regions(anyInt(), anyInt())).thenReturn(new ApiResponse<>(
                ErrorCode.INTERNAL_ERROR.code(), "服务内部错误", null, null, Instant.now()));

        assertThatThrownBy(() -> statsService.snapshot())
                .isInstanceOf(StatsDependencyException.class)
                .hasMessageContaining("服务内部错误");
        // 失败不写缓存：否则这 5 分钟里每次请求都拿到一份「空成功」
        verify(cache, never()).put(any(StatsSnapshot.class));
    }

    /* ---------- B3：最近一次到访 ---------- */

    @Test
    @DisplayName("B3：同市多条记录取最晚的那天，省市两级各自算")
    void shouldTakeLatestVisitPerRegion() {
        givenPages(Map.of(1, page(4,
                region("330106", "浙江省", "杭州市", "2024-04-06"),
                region("330108", "浙江省", "杭州市", "2026-10-03"),
                region("330110", "浙江省", "杭州市", "2025-01-15"),
                region("330203", "浙江省", "宁波市", "2023-08-01"))));

        StatsSnapshot snapshot = statsService.snapshot();

        // 省：max(四条) = 2026-10-03
        assertThat(snapshot.provinces()).containsExactly(
                new RegionLightup("330000", "浙江省", 4, LocalDate.of(2026, 10, 3)));
        // 市：杭州 max(三条) = 2026-10-03，宁波只有一条
        assertThat(snapshot.cities()).containsExactly(
                new RegionLightup("330100", "杭州市", 3, LocalDate.of(2026, 10, 3)),
                new RegionLightup("330200", "宁波市", 1, LocalDate.of(2023, 8, 1)));
    }

    @Test
    @DisplayName("B3：缺日期的记录不参与比较，也不会把已有结果冲成 null")
    void shouldIgnoreNullDates() {
        givenPages(Map.of(1, page(3,
                region("330106", "浙江省", "杭州市", "2024-04-06"),
                region("330108", "浙江省", "杭州市", null),
                region("330110", "浙江省", "杭州市", null))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).containsExactly(
                new RegionLightup("330000", "浙江省", 3, LocalDate.of(2024, 4, 6)));
        assertThat(snapshot.cities()).containsExactly(
                new RegionLightup("330100", "杭州市", 3, LocalDate.of(2024, 4, 6)));
    }

    @Test
    @DisplayName("B3：全都拿不到日期时为 null（前端据此留空，而不是显示 1970）")
    void shouldYieldNullWhenNoDates() {
        givenPages(Map.of(1, page(1, region("330106", "浙江省", "杭州市", null))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces().get(0).lastVisitedOn()).isNull();
        assertThat(snapshot.cities().get(0).lastVisitedOn()).isNull();
    }

    @Test
    @DisplayName("B3：没有 adcode 的记录不参与聚合，也不贡献日期")
    void adcodeLessRowDoesNotAffectLast() {
        givenPages(Map.of(1, page(2,
                region("330106", "浙江省", "杭州市", "2024-04-06"),
                region(null, null, null, "2026-12-31"))));

        StatsSnapshot snapshot = statsService.snapshot();

        assertThat(snapshot.provinces()).containsExactly(
                new RegionLightup("330000", "浙江省", 1, LocalDate.of(2024, 4, 6)));
        assertThat(snapshot.placeCount()).isEqualTo(2);
    }

    /** 按页码造响应；未声明的页码一律返回空页，模拟「翻过头了」。 */
    private void givenPages(Map<Integer, RegionPageResponse> pages) {
        when(placeClient.regions(anyInt(), anyInt())).thenAnswer(invocation -> {
            int page = invocation.getArgument(0);
            RegionPageResponse data = pages.get(page);
            if (data == null) {
                long total = pages.values().iterator().next().total();
                data = new RegionPageResponse(List.of(), total);
            }
            return ApiResponse.ok(data);
        });
    }

    private static RegionPageResponse page(long total, Region... regions) {
        return new RegionPageResponse(List.of(regions), total);
    }

    private static Region region(String adcode, String province, String city) {
        return new Region(adcode, province, city, null);
    }

    private static Region region(String adcode, String province, String city, String visitedOn) {
        return new Region(adcode, province, city, visitedOn == null ? null : LocalDate.parse(visitedOn));
    }
}

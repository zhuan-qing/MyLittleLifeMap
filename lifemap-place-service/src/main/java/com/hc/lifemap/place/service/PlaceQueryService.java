package com.hc.lifemap.place.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.client.MediaPhotoVO;
import com.hc.lifemap.place.dto.PageResult;
import com.hc.lifemap.place.dto.PlaceListItemVO;
import com.hc.lifemap.place.dto.PlacePhotoVO;
import com.hc.lifemap.place.dto.PlaceVO;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 地点读取侧：时间轴列表与单条详情。只管"按什么条件查、查出来长什么样"，不写库。
 *
 * <p>入参规整放在这里而不是 controller：T12 的内部接口会直接调本服务，
 * 校验只写在 controller 时那条路径就成了缺口。</p>
 *
 * <p><b>B1：列表带照片张数与封面。</b>照片在 media_db，按数据归属原则由 place 调
 * media 的内部接口聚合，一次 IN 查询覆盖整页，不做 N+1。跨服务失败时整页降级为
 * {@code photoCount=null}，列表照常返回——列表接口不能因为"次要信息拿不到"而 500。</p>
 */
@Service
public class PlaceQueryService {

    private static final Logger log = LoggerFactory.getLogger(PlaceQueryService.class);

    /** 一屏左栏约 10 条，20 条足够覆盖首次滚动。 */
    public static final int DEFAULT_SIZE = 20;

    /** 上限：再大响应体开始明显变重，左栏一次也渲染不完。 */
    public static final int MAX_SIZE = 100;

    private final PlaceMapper placeMapper;
    private final MediaPhotoClient mediaPhotoClient;

    public PlaceQueryService(PlaceMapper placeMapper, MediaPhotoClient mediaPhotoClient) {
        this.placeMapper = placeMapper;
        this.mediaPhotoClient = mediaPhotoClient;
    }

    /**
     * 时间轴分页：默认全部年份，最近去的排最前。
     *
     * @param page 页码，从 1 开始；小于 1 抛 10400
     * @param size 每页条数，进来先规整到 1–100
     * @param year 年份筛选，null 表示不限
     */
    public PageResult<PlaceListItemVO> list(long page, long size, Integer year) {
        if (page < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须从 1 开始");
        }

        // LIMIT 由 T01 注册的 PaginationInnerInterceptor 拼出，缺了它会退化成全表查
        Page<Place> result = placeMapper.selectPage(Page.of(page, normalizeSize(size)), timelineQuery(year));

        Map<Long, PhotoBrief> photos = loadPhotoBriefs(result.getRecords());
        return PageResult.of(result, place -> {
            // photos 为 null = 跨服务调用失败：整页字段留 null，表示"没问到"
            PhotoBrief brief = photos == null ? null : photos.get(place.getId());
            return brief == null
                    ? PlaceListItemVO.from(place)
                    : PlaceListItemVO.from(place, brief.count(), brief.coverUrl());
        });
    }

    /** 单条详情。软删的记录对外等同不存在，返回 10404 而不是给一条已删除的数据。 */
    public PlaceVO detail(long id) {
        Place place = placeMapper.selectById(id);
        if (place == null || place.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "地点不存在");
        }
        return PlaceVO.from(place);
    }

    /**
     * 一条记录的全部照片（B2），顺序由 media 固定为 {@code id ASC}（上传顺序）。
     *
     * <p><b>为什么先查库再问 media</b>：地点不存在时应该 10404，而不是返回一个空数组 ——
     * 前端拿到空数组会渲染"这条记录没有照片"，那是在说谎。</p>
     *
     * <p><b>media 不可用时不降级成空数组</b>：空数组是"确实没有照片"的语义，
     * 拿它表示"没问到"会让用户以为照片丢了。这里抛 50000 + 一句人话，
     * 前端据此显示可重试的错误块，而不是空态。</p>
     */
    public List<PlacePhotoVO> photos(long id) {
        Place place = placeMapper.selectById(id);
        if (place == null || place.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "地点不存在");
        }

        Map<Long, List<MediaPhotoVO>> raw;
        try {
            raw = mediaPhotoClient.byPlaceIds(List.of(id));
        } catch (RuntimeException ex) {
            log.warn("拉取照片失败 placeId={} 原因={}", id, ex.getClass().getSimpleName());
            throw new BizException(ErrorCode.INTERNAL_ERROR, "照片服务暂时不可用，请稍后重试");
        }
        if (raw == null) {
            return List.of();
        }
        List<MediaPhotoVO> list = raw.get(id);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return list.stream().map(PlacePhotoVO::from).toList();
    }

    /* ---------- 照片摘要 ---------- */

    /**
     * 一页记录的照片摘要：{@code placeId → (张数, 封面地址)}。
     *
     * <p>返回值语义（调用方靠它区分"没有照片"与"没问到"）：</p>
     * <ul>
     *   <li>调用成功：每个 id 都有条目，没有照片的地点 {@code count=0}、{@code coverUrl=null}；</li>
     *   <li>调用失败：返回 {@code null}，调用方整体降级，字段留 null。</li>
     * </ul>
     */
    private Map<Long, PhotoBrief> loadPhotoBriefs(List<Place> places) {
        if (places == null || places.isEmpty()) {
            return Map.of();
        }

        List<Long> ids = places.stream().map(Place::getId).toList();
        if (ids.size() > MediaPhotoClient.MAX_IDS) {
            // 正常不可能发生（列表上限 100 < 200）。真到了这里说明有人绕过了 normalizeSize，
            // 与其让 media 返回 400 再走降级，不如直接跳过并留下一条能被搜到的日志。
            log.warn("一页地点数 {} 超过 media 内部接口上限 {}，本次不取照片信息", ids.size(), MediaPhotoClient.MAX_IDS);
            return null;
        }

        Map<Long, List<MediaPhotoVO>> raw;
        try {
            raw = mediaPhotoClient.byPlaceIds(ids);
        } catch (RuntimeException ex) {
            // 只记异常类型与规模：Feign 异常里带着完整 URL，虽然不是密钥，但塞满日志没意义
            log.warn("拉取照片摘要失败，本页降级为无照片信息 ids={} 原因={}",
                    ids.size(), ex.getClass().getSimpleName());
            return null;
        }

        // 先按"确实没有照片"铺满，再用 media 的返回覆盖 —— 这样"没出现在 map 里"才等于 0
        Map<Long, PhotoBrief> briefs = new HashMap<>(ids.size() * 2);
        for (Long id : ids) {
            briefs.put(id, new PhotoBrief(0, null));
        }
        if (raw == null) {
            return briefs;
        }
        raw.forEach((placeId, photos) -> {
            if (placeId == null || photos == null || photos.isEmpty()) {
                return;
            }
            // 顺序由 media 固定为 place_id ASC, id ASC，第一张就是 id 最小的那张，用它当封面
            briefs.put(placeId, new PhotoBrief(photos.size(), photos.get(0).thumbUrl()));
        });
        return briefs;
    }

    /** @param count 照片张数，0 表示确实没有 @param coverUrl 封面的预签名地址，没有照片时为 null */
    private record PhotoBrief(int count, String coverUrl) {
    }

    /* ---------- 查询条件 ---------- */

    /**
     * 条件三件事：软删过滤、年份区间、稳定排序。
     *
     * <p>年份走区间而不是 {@code EXTRACT(YEAR FROM visited_on)}：后者对列做函数运算，
     * {@code idx_place_visited_on} 用不上，数据一多就变全表扫描。</p>
     *
     * <p>补 {@code id DESC}：同一天可能打卡多个地方，只按日期排时 PG 不保证同值行顺序稳定，
     * 翻页会出现"第 2 页又看到第 1 页的记录"。</p>
     */
    private LambdaQueryWrapper<Place> timelineQuery(Integer year) {
        LambdaQueryWrapper<Place> wrapper = Wrappers.lambdaQuery(Place.class)
                .isNull(Place::getDeletedAt)
                .orderByDesc(Place::getVisitedOn)
                .orderByDesc(Place::getId);

        if (year != null) {
            LocalDate start = LocalDate.of(year, 1, 1);
            wrapper.ge(Place::getVisitedOn, start).lt(Place::getVisitedOn, start.plusYears(1));
        }
        return wrapper;
    }

    /** {@code size≤0} 视为没传取默认值；超过上限直接压到 100（少一屏比报错好）。 */
    private long normalizeSize(long size) {
        if (size < 1) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }
}

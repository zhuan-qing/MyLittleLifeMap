package com.hc.lifemap.place.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hc.lifemap.common.api.ApiResponse;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.entity.PlaceEvent;
import com.hc.lifemap.place.mapper.PlaceEventMapper;
import com.hc.lifemap.place.mapper.PlaceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 只对内网的事件接口：把待处理的删除事件交给 media 的对账任务，并接受它的回执（P6-T03）。
 *
 * <p>为什么要有它：{@code place_event} 在 place 库里，照片对象在 media 的桶里，按数据归属
 * 两边都不能直连对方的库。对账任务需要"哪些地点删了、还有哪些事件没消费"，只能由这里回答。</p>
 *
 * <p>「确认地点是否已删」没有单独开一个接口：它和对账要的其它字段是同一次查询能拿到的，
 * 分成两个接口只会让 media 对每个事件多打一次 RPC。{@code placeDeleted} 随事件一起回。</p>
 *
 * <p><b>网关不路由 {@code /internal/**}</b>：这两个接口没有鉴权，暴露到公网等于给任何人一个
 * "把整库照片标记为可删"的开关。</p>
 */
@RestController
@RequestMapping("/internal/place-events")
public class InternalPlaceEventController {

    private static final Logger log = LoggerFactory.getLogger(InternalPlaceEventController.class);

    /** 单次最多给 1000 条：对账是每日批处理，没有"一次要一万条"的合理场景。 */
    private static final int MAX_LIMIT = 1000;

    private final PlaceEventMapper placeEventMapper;
    private final PlaceMapper placeMapper;

    public InternalPlaceEventController(PlaceEventMapper placeEventMapper, PlaceMapper placeMapper) {
        this.placeEventMapper = placeEventMapper;
        this.placeMapper = placeMapper;
    }

    /**
     * 待处理事件（{@code status=0}）按 id 升序取一批，带上"地点现在是否已删"。
     *
     * @param limit 本批最多几条，默认 500，超出 1000 压到 1000
     */
    @GetMapping("/pending")
    public ApiResponse<List<PendingEvent>> pending(@RequestParam(defaultValue = "500") int limit) {
        List<PlaceEvent> events = placeEventMapper.selectPending(Math.clamp(limit, 1, MAX_LIMIT));
        if (events.isEmpty()) {
            return ApiResponse.ok(List.of());
        }

        Set<Long> placeIds = events.stream().map(PlaceEvent::getPlaceId).collect(Collectors.toSet());
        Map<Long, Place> alive = placeMapper.selectList(Wrappers.<Place>lambdaQuery()
                        .select(Place::getId, Place::getDeletedAt)
                        .in(Place::getId, placeIds))
                .stream()
                .collect(Collectors.toMap(Place::getId, Function.identity()));

        List<PendingEvent> result = events.stream()
                .map(event -> new PendingEvent(event.getId(), event.getPlaceId(), event.getEventType(),
                        // 地点行都不在了（被物理删）时也算已删：没人再能引用它，照片就是孤儿
                        !isAlive(alive.get(event.getPlaceId()))))
                .toList();
        log.info("对账取待处理事件: 条数={} 其中地点已删={}", result.size(),
                result.stream().filter(PendingEvent::placeDeleted).count());
        return ApiResponse.ok(result);
    }

    /**
     * 回执：把这批事件置为已处理。
     *
     * <p>幂等：重复 ack 同一批时第二次影响 0 行，{@code data} 就是实际标记数。调用方（media）
     * 可以据此发现"这批已被别人消费过"，而不必让事务失败。</p>
     *
     * @param ids 已处理完的事件 id，空集合直接回 0，不发 SQL
     */
    @PostMapping("/ack")
    public ApiResponse<Integer> ack(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ApiResponse.ok(0);
        }
        // 去重：同一个 id 传两遍是调用方的 bug，不该让 UPDATE ... IN 里的重复值影响行数口径
        Set<Long> distinct = new HashSet<>(ids);
        int acked = placeEventMapper.markProcessed(distinct, OffsetDateTime.now());
        log.info("对账回执: 提交={} 实际标记={}", distinct.size(), acked);
        return ApiResponse.ok(acked);
    }

    private static boolean isAlive(Place place) {
        return place != null && place.getDeletedAt() == null;
    }

    /**
     * 对账要的一条事件。
     *
     * @param id           事件 id，media 回执时原样带回
     * @param placeId      事件关联的地点
     * @param eventType    当前只有 {@code PLACE_DELETED}
     * @param placeDeleted 地点此刻是否已软删；false 说明事件与现状不符（例如事件写入后地点被恢复），
     *                     media 不该按"已删"去清照片
     */
    public record PendingEvent(Long id, Long placeId, String eventType, boolean placeDeleted) {
    }
}

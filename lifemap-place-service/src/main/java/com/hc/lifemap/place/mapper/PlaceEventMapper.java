package com.hc.lifemap.place.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hc.lifemap.place.entity.PlaceEvent;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;

/**
 * place_event 的单表 CRUD；写入在 P1-T09，消费侧（media 的每日对账）在 P6-T03 落地。
 *
 * <p>两个"给对账用"的方法都刻意做成条件更新 / 带 LIMIT 的查询，而不是"查出来再逐条改"：
 * 对账任务每天只跑一次、可能跨越一整天的事件积压，条件写进 SQL 里才能保证重复跑不会重复计数。</p>
 */
@Mapper
public interface PlaceEventMapper extends BaseMapper<PlaceEvent> {

    /**
     * 取最老的一批待处理事件，按 id 升序。
     *
     * <p>用注解 SQL 而不是 {@code Wrappers.last("limit n")}：后者是把字符串拼进 SQL，
     * 参数一旦来自外部就有注入面；注解 SQL 走 {@code #{limit}} 预编译，顺手也把"这个查询
     * 必须有上限"写在签名上——没有 LIMIT 的话，事件堆积到几万条时一次全查回来就爆了。</p>
     *
     * <p>只查 status=0：{@code 1} 是已处理，不该再被消费；{@code 2} 是失败，留给人工判断，
     * 自动重试会把"永远处理不了的那条"每天重跑一遍，日志里除了噪声什么也拿不到。</p>
     */
    @Select("""
            SELECT id, place_id, event_type, status, created_at, processed_at
            FROM place_event
            WHERE status = 0
            ORDER BY id
            LIMIT #{limit}
            """)
    List<PlaceEvent> selectPending(@Param("limit") int limit);

    /**
     * 标记已处理：{@code status 0 → 1} 并写 {@code processed_at}。
     *
     * <p>条件里带 {@code status = 0} 是幂等的关键：任务重跑、两个实例同时跑、上游重发 ack，
     * 第二次影响 0 行，调用方据此就知道"这批别人已经处理过了"，不会重复计数。</p>
     *
     * @return 实际被标记的行数，正常情况下等于 {@code ids.size()}
     */
    default int markProcessed(Collection<Long> ids, OffsetDateTime processedAt) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        return update(null, Wrappers.<PlaceEvent>lambdaUpdate()
                .in(PlaceEvent::getId, ids)
                .eq(PlaceEvent::getStatus, 0)
                .set(PlaceEvent::getStatus, 1)
                .set(PlaceEvent::getProcessedAt, processedAt));
    }
}

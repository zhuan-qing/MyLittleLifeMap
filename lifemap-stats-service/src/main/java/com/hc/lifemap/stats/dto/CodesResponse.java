package com.hc.lifemap.stats.dto;

import java.util.List;

/**
 * {@code GET /internal/places/codes} 的 data 部分（dev_doc §6.3）。
 *
 * <p>stats 侧只关心「有哪些 adcode」与「一共多少条」，省份/城市名不在这里——名字要等
 * T02 聚合时按 adcode 反查，place 的内部接口不负责翻译。</p>
 *
 * @param codes 本页去重后的 adcode，可能为空列表（一条地点都没有时）
 * @param total 去重后的总数，调用方据此判断还要不要继续翻页
 */
public record CodesResponse(List<String> codes, long total) {

    /**
     * 空页判定：翻页循环的终止条件，避免聚合侧各写一份 null 判断。
     *
     * <p>下游理论上不会给 null（SQL 里已过滤），但 Feign 解码的是外部数据，
     * 这里挡一次比让调用方吃 NPE 便宜。</p>
     */
    public boolean isEmpty() {
        return codes == null || codes.isEmpty();
    }
}

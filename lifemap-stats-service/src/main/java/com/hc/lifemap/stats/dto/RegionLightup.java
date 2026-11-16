package com.hc.lifemap.stats.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;

/**
 * 一个省市点亮的条目：谁、叫什么、去了几个地方。
 *
 * @param adcode 省为 {@code left(adcode,2)+"0000"}，市为 {@code left(adcode,4)+"00"}
 * @param name   省名/市名，来自 place 库；缺失时退化为 adcode 本身（宁可显示 330000，
 *               也不要显示空字符串——那样前端会以为数据坏了）
 * @param count  该省/市下的地点条数，不是 adcode 去重数
 * @param lastVisitedOn 该省/市下最近一次到访（B3 加的），取 max(visited_on)；
 *                      没有任何有效日期时为 null——前端据此决定显示"最近"还是留空
 */
public record RegionLightup(
        String adcode,
        String name,
        int count,
        @JsonFormat(pattern = "yyyy-MM-dd") LocalDate lastVisitedOn) {
}

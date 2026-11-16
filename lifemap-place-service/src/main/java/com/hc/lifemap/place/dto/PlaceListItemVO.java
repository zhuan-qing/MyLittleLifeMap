package com.hc.lifemap.place.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.hc.lifemap.place.entity.Place;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 左栏一行：只带渲染列表真正需要的字段。
 *
 * <p>不是把实体字段原样透出，而是按列表需要裁剪：{@code deletedAt}、时间戳、两套坐标
 * 对列表页没有意义，多带一个字段就多一份被前端误用的可能。</p>
 *
 * <p><b>{@code photoCount} / {@code thumbUrl} 的 null 不等于 0</b>（B1 落地时定的口径）：</p>
 * <ul>
 *   <li>{@code photoCount = 0}：照片数问到了，这条记录确实没有照片；</li>
 *   <li>{@code photoCount = null}：没问到（media 不可用），前端应当整段不渲染，
 *       而不是显示"0 张"——那是在替用户断言一件我们并不知道的事。</li>
 * </ul>
 * <p>同理 {@code thumbUrl} 为 null 时前端用色块占位。</p>
 *
 * <p>{@code thumbUrl} 现在是**原图的预签名地址**（media 的派生图 P2-T03/T04 未做），
 * 会随签名过期失效，前端不要把它存起来长期用。</p>
 */
public record PlaceListItemVO(
        Long id,
        String name,
        BigDecimal lng,
        BigDecimal lat,
        String adcode,
        String province,
        String city,
        @JsonFormat(pattern = "yyyy-MM-dd") LocalDate visitedOn,
        Integer rating,
        String note,
        Integer photoCount,
        String thumbUrl) {

    /** 不带照片信息的一条：媒体服务不可用时的降级结果，也是详情路径不需要照片时的取值。 */
    public static PlaceListItemVO from(Place place) {
        return from(place, null, null);
    }

    /**
     * @param photoCount 照片张数；null 表示"没问到"，0 表示"确实没有"
     * @param thumbUrl   封面（id 最小的那张）的预签名地址；没有照片或没问到时为 null
     */
    public static PlaceListItemVO from(Place place, Integer photoCount, String thumbUrl) {
        return new PlaceListItemVO(
                place.getId(),
                place.getName(),
                place.getLng(),
                place.getLat(),
                place.getAdcode(),
                place.getProvince(),
                place.getCity(),
                place.getVisitedOn(),
                place.getRating(),
                place.getNote(),
                photoCount,
                thumbUrl);
    }
}

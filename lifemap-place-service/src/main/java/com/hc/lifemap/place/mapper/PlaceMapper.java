package com.hc.lifemap.place.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hc.lifemap.place.dto.RegionRow;
import com.hc.lifemap.place.entity.Place;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

/**
 * place 单表 CRUD 由 {@link BaseMapper} 提供；只有 T12 的 adcode 去重查询用注解 SQL
 * （为一条查询建 XML 不划算）。
 *
 * <p>标 {@code @Mapper} 而不是在启动类上开 {@code @MapperScan}：两者等效，但前者把"我是 Mapper"
 * 这个事实留在文件里，新增 Mapper 不用回头改启动类。</p>
 */
@Mapper
public interface PlaceMapper extends BaseMapper<Place> {

    /**
     * 有效记录里去重后的 adcode，按字典序翻页。
     *
     * <p>排除软删与 null：软删的地点不该继续为省市点亮贡献，没有 adcode 的记录也参与不了聚合。</p>
     */
    @Select("""
            SELECT DISTINCT adcode FROM place
            WHERE deleted_at IS NULL AND adcode IS NOT NULL
            ORDER BY adcode
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<String> selectDistinctAdcodes(@Param("limit") int limit, @Param("offset") int offset);

    /** 去重后的总数，供调用方判断还能不能继续翻页。 */
    @Select("SELECT count(DISTINCT adcode) FROM place WHERE deleted_at IS NULL AND adcode IS NOT NULL")
    long countDistinctAdcodes();

    /**
     * 逐条有效地点的行政区信息（**不去重**），供 stats 做「去了几个地方」的聚合。
     *
     * <p>与 {@link #selectDistinctAdcodes} 的区别是口径：那条给「去过哪些区」，
     * 这条给「去了几次」。点亮面板的深浅代表后者，同城不同区的三条记录要算三次。</p>
     *
     * <p>不过滤 adcode 为 null：这些记录点亮不了，但属地点的总数，
     * 统计卡的 placeCount 少了它们就与 {@code /api/places} 的 total 对不上。</p>
     *
     * <p>按 id 排序而不是 adcode：翻页要求排序键唯一。adcode 大量重复，
     * 同值行在 PG 里顺序不保证稳定，LIMIT/OFFSET 会漏行或重复行。</p>
     *
     * <p>{@code visited_on} 是 B3 加的：stats 用它算每个省市的「最近一次到访」。
     * 有索引 {@code idx_place_visited_on}，但这里不按它排序（排序键仍得是唯一键）。</p>
     */
    @Select("""
            SELECT adcode, province, city, visited_on FROM place
            WHERE deleted_at IS NULL
            ORDER BY id
            LIMIT #{limit} OFFSET #{offset}
            """)
    @ConstructorArgs({
            @Arg(column = "adcode", javaType = String.class),
            @Arg(column = "province", javaType = String.class),
            @Arg(column = "city", javaType = String.class),
            @Arg(column = "visited_on", javaType = LocalDate.class)
    })
    List<RegionRow> selectRegionRows(@Param("limit") int limit, @Param("offset") int offset);

    /** 全部有效地点数（含没有 adcode 的），与 {@code GET /api/places} 的 total 同口径。 */
    @Select("SELECT count(*) FROM place WHERE deleted_at IS NULL")
    long countPlaces();
}

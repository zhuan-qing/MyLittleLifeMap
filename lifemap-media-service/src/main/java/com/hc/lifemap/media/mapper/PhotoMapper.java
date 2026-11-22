package com.hc.lifemap.media.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hc.lifemap.media.entity.Photo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;

/**
 * photo 单表 CRUD 由 {@link BaseMapper} 提供；按 place_id 的批量查询在 T07 用注解 SQL 补。
 *
 * <p>标 {@code @Mapper} 而不是在启动类上开 {@code @MapperScan}：把"我是 Mapper"留在文件里，
 * 新增 Mapper 不用回头改启动类。</p>
 */
@Mapper
public interface PhotoMapper extends BaseMapper<Photo> {

    /**
     * 按地点批量取有效照片（T07 的内部接口用），一次 IN 查询，不让调用方按地点循环。
     *
     * <p>用默认方法而不是 XML/注解 SQL：条件都是单表等值与 IN，交给条件构造器更不容易写错，
     * 也不必为一条查询多维护一个映射文件。排序固定 place_id + id，保证前端拿到的顺序稳定。</p>
     */
    default List<Photo> selectByPlaceIds(Collection<Long> placeIds) {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .in(Photo::getPlaceId, placeIds)
                .isNull(Photo::getDeletedAt)
                .orderByAsc(Photo::getPlaceId)
                .orderByAsc(Photo::getId));
    }

    /**
     * 全部有效照片的元数据（P6-T02 导出用），排序与 {@link #selectByPlaceIds} 一致。
     *
     * <p>不分页也不按地点过滤：导出要的是"整个库的原图清单"，一次拿完比按 200 个地点分片
     * 简单得多，而一行元数据只有几百字节 —— 500 张照片也就 100KB 左右，真正吃内存的是
     * 图片字节，那部分由 {@code /internal/photos/stream} 一张一张流出去。</p>
     *
     * <p>只查元数据、不查 {@code webp_key}/{@code thumb_key}（实体是全字段查的，这里共用
     * 实体没有额外代价）——导出只要原图，派生图不进包。</p>
     */
    default List<Photo> selectAllForExport() {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .isNull(Photo::getDeletedAt)
                .orderByAsc(Photo::getPlaceId)
                .orderByAsc(Photo::getId));
    }

    /**
     * 某地点名下的全部照片，**含已软删的**（P6-T03 对账用）。
     *
     * <p>为什么不复用 {@link #selectByPlaceIds}：那个多一个 {@code deleted_at IS NULL}，
     * 是给详情页用的口径。对账要的恰恰是"这个地点的所有对象"，已软删的行也可能留着对象
     * （P2-T06 删对象失败时只记日志、不回滚），漏掉它们就等于永远清不掉那批残留。</p>
     */
    default List<Photo> selectByPlaceIdIncludingDeleted(long placeId) {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .eq(Photo::getPlaceId, placeId)
                .orderByAsc(Photo::getId));
    }

    /**
     * 全部**有效**照片的四个 key（P6-T03 的孤儿判定基准），只取这几列。
     *
     * <p>只用有效行做基准是有意的：一条已软删的记录不该再"占着"对象，否则照片删除时对象没删掉
     * 的那些残留永远被这行记录保护着，扫描永远认为它们有用。宽限期由对象自身的写入时间兜，
     * 不靠记录状态兜。</p>
     *
     * <p>V4 加了 {@code mid_key}：少选这一列，mids/ 下的对象就会被判成孤儿删掉。</p>
     */
    default List<Photo> selectLiveKeys() {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .select(Photo::getId, Photo::getObjectKey, Photo::getWebpKey, Photo::getMidKey,
                        Photo::getThumbKey)
                .isNull(Photo::getDeletedAt));
    }

    /**
     * 待补中间档的照片（V4 回填用）：{@code mid_key} 为空、且没被软删，按 id 升序取一批。
     *
     * <p>按 id 升序而不是随机：回填从老照片开始，跑完一轮就是一个连续区间，
     * 下次再查直接从新的缺口继续，不会在库里反复打转。</p>
     *
     * <p>{@code LIMIT} 走 {@code last()}：limit 是调用方给的 int，没有拼接外部输入的风险。</p>
     */
    default List<Photo> selectMissingMid(int limit) {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .isNull(Photo::getMidKey)
                .isNull(Photo::getDeletedAt)
                .orderByAsc(Photo::getId)
                .last("LIMIT " + limit));
    }

    /**
     * 某批次下的有效照片，按批内顺序排（T14 的进度查询、T16 的恢复都靠它）。
     *
     * <p>排序用 {@code batch_seq} 而不是 id：并发上传时 id 的先后取决于谁先提交，
     * 而用户看到的顺序应该是他选照片的顺序。</p>
     */
    default List<Photo> selectByBatchId(long batchId) {
        return selectList(Wrappers.<Photo>lambdaQuery()
                .eq(Photo::getBatchId, batchId)
                .isNull(Photo::getDeletedAt)
                .orderByAsc(Photo::getBatchSeq)
                .orderByAsc(Photo::getId));
    }

    /**
     * 批次里的有效张数。进度一律用它，不用内存计数——刷新或多标签页之后内存数必然分叉。
     */
    default long countByBatchId(long batchId) {
        return selectCount(Wrappers.<Photo>lambdaQuery()
                .eq(Photo::getBatchId, batchId)
                .isNull(Photo::getDeletedAt));
    }

    /**
     * 把一个地点名下所有有效照片一次标记软删（P6-T03 对账用）。
     *
     * <p>写成一条 {@code UPDATE} 而不是"查出来再逐条 {@code updateById}"：一个地点可能有几十张
     * 照片，逐条更新就是几十次往返，而且中途失败会留下"删了一半"的中间态。一条语句要么全标、
     * 要么一行不动，跟 {@code PhotoCommandService} 里那条单张软删的条件一致
     * （都带 {@code deleted_at IS NULL}，重复跑不会改动已删的行）。</p>
     *
     * @return 本次真正被标记的行数，已软删的不计
     */
    @Update("""
            UPDATE photo SET deleted_at = #{deletedAt}
            WHERE place_id = #{placeId} AND deleted_at IS NULL
            """)
    int softDeleteByPlaceId(@Param("placeId") long placeId, @Param("deletedAt") OffsetDateTime deletedAt);

    /**
     * 把一个批次下的有效照片一次标记软删（T15 撤销用）。
     *
     * <p>与 {@link #softDeleteByPlaceId} 同一写法：一条 {@code UPDATE} 要么全标、要么一行不动。
     * 带 {@code deleted_at IS NULL}，所以重复撤销不会改动已删的行。</p>
     *
     * @return 本次真正被标记的行数，已软删的不计
     */
    @Update("""
            UPDATE photo SET deleted_at = #{deletedAt}
            WHERE batch_id = #{batchId} AND deleted_at IS NULL
            """)
    int softDeleteByBatchId(@Param("batchId") long batchId, @Param("deletedAt") OffsetDateTime deletedAt);

    /**
     * 把批次里的若干照片绑定到一条记录（T16 确认用）。
     *
     * <p>一条 {@code UPDATE} 做两件事：写入 {@code place_id}、清空 {@code batch_id}。
     * 清空是必须的——{@link #selectByBatchId} 与 {@code countByBatchId} 都按
     * {@code batch_id} 过滤，不清的话这批照片会永远算在"未处理"里，
     * 批次也永远到不了"全部确认"。</p>
     *
     * <p>{@code batch_id} 条件保证只动本批次的照片：前端传错 id 也绑不走别的批次。</p>
     *
     * @return 实际绑定行数，小于 {@code photoIds.size()} 说明有 id 不属于本批次或已软删
     */
    default int bindToPlace(long batchId, long placeId, Collection<Long> photoIds) {
        return update(null, Wrappers.<Photo>lambdaUpdate()
                .eq(Photo::getBatchId, batchId)
                .in(Photo::getId, photoIds)
                .isNull(Photo::getDeletedAt)
                .set(Photo::getPlaceId, placeId)
                .set(Photo::getBatchId, null));
    }
}

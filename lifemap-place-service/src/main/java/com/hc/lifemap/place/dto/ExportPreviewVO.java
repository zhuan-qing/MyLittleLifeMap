package com.hc.lifemap.place.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 导出预演（{@code GET /api/export/preview}）：真正下载之前，先让用户看清"包里会有什么"。
 *
 * <p>为什么值得多一个接口：现在的流程是"点生成 → 下载完 → 解压 → 发现不对"。
 * 而 {@code ExportService.prepare()} 本来就在发响应头**之前**把地点与照片清单算好了
 * （否则 media 挂掉时没法返回 JSON 错误）——把它序列化出来几乎零成本，
 * 却能把"猜"换成"看"。</p>
 *
 * <p>预演只读库、不写盘、不改任何状态；同一个筛选条件下，它给的条数与最终包里的条数一致。</p>
 *
 * @param counts        条数与两类"没进包"的照片：未挂地点的、缺缩略图的
 * @param sizes         原图字节数是**精确**的（{@code photo.bytes} 求和）；
 *                      缩略图在导出清单里没有字节数，只能按经验值估算，故整体写"约"
 * @param groups        按 年-月-城市 分组，与包内目录一一对应，顺序即目录顺序
 * @param warnings      需要用户知道但不足以拦住导出的情况（一条一句人话）
 */
public record ExportPreviewVO(int version, OffsetDateTime exportedAt,
                              Counts counts, Sizes sizes, List<GroupVO> groups,
                              List<String> warnings) {

    /** {@code unassignedPhotos} 还没挂到地点（导入确认之前），不会进包。 */
    public record Counts(int places, int photos, int unassignedPhotos, int missingThumbs) {
    }

    public record Sizes(long originals, long thumbs, long estimated) {
    }

    /** 一个"年-月-城市"分组；{@code year}/{@code month} 为 null 表示日期缺失。 */
    public record GroupVO(String key, Integer year, Integer month, String city,
                          int places, int photos, long bytes, List<ItemVO> items) {
    }

    /**
     * 分组里的一次到访。
     *
     * <p>{@code folder} 是它在包里的位置（相对包根），前端不用自己拼日期规则——
     * 拼错一次，预览里的路径就和真包里的不一样了。</p>
     */
    public record ItemVO(long id, String name, String city, String folder, LocalDate visitedOn,
                         int daySeq, int photos, Integer rating, String note) {
    }
}

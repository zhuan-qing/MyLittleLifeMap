package com.hc.lifemap.place.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.client.MediaExportPhoto;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceMapper;
import feign.Request;
import feign.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 全量导出（P6-T02）：{@code place.json} + {@code originals/...} 打成一个 zip，流式写出。
 *
 * <p>导出的意义是"数据只在本机，硬盘坏了就全没了"，所以它对失败的容忍度比任何页面都低：
 * 宁可整包失败，也不要给一个悄悄少了一半照片的 zip。</p>
 *
 * <p><b>内存口径（本类最要紧的一条）</b>：逐张照片 {@code putNextEntry} 之后直接
 * {@code transferTo}，任何时候堆里只有一个 8KB 的复制缓冲。以前"一次把 500 张读进内存"
 * 的写法在这个量级会直接 OOM。元数据（{@code place.json}）虽然也走同一个 zip 流，
 * 但它是用小对象拼出来的，500 条记录不过几十 KB。</p>
 *
 * <p><b>单张照片取不到时怎么办</b>：跳过这一张、记 WARN、在清单里计入
 * {@code missingPhotos}，不中断整包。理由是"少一张"和"一张都没有"是两种事故，
 * 前者还能救回 99%，后者让人以为数据丢了。清单写在**最后**，就是为了让它的照片列表
 * 与包里真实存在的文件逐一对应，而不是先许愿再可能落空。</p>
 *
 * <p><b>文件名为什么没有中文</b>：zip 里的条目统一是 ASCII（{@code originals/p12/2026-10-03_01.png}）。
 * 中文条目在 Java 里会以 UTF-8 写入并置 EFS 标记，Windows 10/11 的资源管理器能认，但
 * 老版 WinRAR/7-Zip 与 GBK 环境仍可能解成乱码。地点名本来就不是文件名的一部分——
 * 它完整地写在 {@code place.json} 里，靠 JSON 关联，不靠目录名。</p>
 */
@Service
public class ExportService {

    private static final Logger log = LoggerFactory.getLogger(ExportService.class);

    /** 清单文件名（dev_doc §9.6 写的就是 {@code place.json}）。 */
    public static final String MANIFEST_ENTRY = "place.json";

    /** 原图目录前缀，与 dev_doc 的 {@code originals/...} 一致。 */
    private static final String ORIGINALS_PREFIX = "originals/";

    /** 清单格式版本：字段只增不改时 +1，让读的人知道怎么解析。 */
    private static final int MANIFEST_VERSION = 1;

    /** 只认这种扩展名：{@code .jpg} / {@code .png} / {@code .webp} / {@code .heic}。 */
    private static final Pattern SAFE_EXT = Pattern.compile("^\\.[a-z0-9]{1,5}$");

    /** 同机取一张原图：连接 2s 与全局配置一致；读 120s 是给"几十 MB 一张"留的余量。 */
    private static final Request.Options PHOTO_OPTIONS =
            new Request.Options(2, TimeUnit.SECONDS, 120, TimeUnit.SECONDS, true);

    private final PlaceMapper placeMapper;
    private final MediaPhotoClient mediaPhotoClient;
    private final ObjectMapper objectMapper;

    public ExportService(PlaceMapper placeMapper, MediaPhotoClient mediaPhotoClient, ObjectMapper objectMapper) {
        this.placeMapper = placeMapper;
        this.mediaPhotoClient = mediaPhotoClient;
        // 清单必须"解压就能看"，所以时间一律 ISO-8601 字符串。
        // 用副本而不是改全局 mapper：全局一旦有人打开 write-dates-as-timestamps，
        // 这个包里就会静默变成一串数字，而导出件没有第二次机会。
        this.objectMapper = objectMapper.copy()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * 把整个库写成一个 zip 到给定输出流。**不关闭** {@code out}：它由容器/调用方负责。
     *
     * <p>内部先 {@link #prepare()} 再 {@link #write(Plan, OutputStream)}。走 HTTP 时请直接调这两个
     * （见 {@code ExportController}）：清单必须在下发响应头之前取到，否则 media 一挂，
     * 客户端拿到的是一个已经回了 200、内容却残缺的 zip。</p>
     *
     * <p>抛 {@link BizException} 的情况：照片清单拿不到（整包失败，因为"哪些照片存在"这件事
     * 没有替代来源）。</p>
     */
    public Stats writeArchive(OutputStream out) throws IOException {
        return write(prepare(), out);
    }

    /**
     * 取导出所需的全部快照：地点列表 + 照片清单。**这一步必须发生在写响应体之前**。
     *
     * <p>失败抛 {@link BizException}（50000），此时一个字节都还没写给客户端，
     * {@code GlobalExceptionHandler} 还能把响应改写成正常的 JSON 错误。</p>
     */
    public Plan prepare() {
        return prepare(null);
    }

    /**
     * 带筛选的导出（前端"导出当前 N 条"）。
     *
     * <p>筛选在**内存里**做，而不是拼进 SQL：导出本来就要把全部地点与照片清单读进内存
     * （见 {@link #loadPlaces()} 与 {@link #loadPhotoIndex()}），再拼一套动态 SQL 只会多一处
     * 与列表接口不一致的过滤逻辑。记录上限是几百条，这点开销可以忽略。</p>
     *
     * <p>一致性要求：过滤结果必须与时间轴页面看到的条数一致，所以 `has=photo` 用的是
     * 照片清单里的实际张数，而不是一条"看起来像"的 SQL 条件。</p>
     */
    public Plan prepare(Filters filters) {
        // 顺序与原先一致：先地点、后照片清单。media 挂掉时仍然在"还没写响应体"的阶段失败，
        // 前端拿到的是正常的 JSON 错误，而不是一个 0 字节的 zip。
        List<Place> all = loadPlaces();
        Map<Long, List<MediaExportPhoto>> photos = loadPhotoIndex();
        return new Plan(applyFilters(all, filters, photos), photos);
    }

    /** 导出筛选条件；全部为 null / 空表示全量导出。字段名与前端 query 一一对应。 */
    public record Filters(Integer year, Integer month, String province, String city,
                          String keyword, String rating, String has) {
    }

    /** 导出快照：一次请求内不变，写完即弃。 */
    public record Plan(List<Place> places, Map<Long, List<MediaExportPhoto>> photosByPlace) {
    }

    /** 按快照写 zip。此时响应头通常已经发出，所以单张照片的失败只能跳过、不能改状态码。 */
    public Stats write(Plan plan, OutputStream out) throws IOException {
        List<Place> places = plan.places();
        Map<Long, List<MediaExportPhoto>> photosByPlace = plan.photosByPlace();

        ZipOutputStream zip = new ZipOutputStream(out);
        // 照片本身已经压过（jpg/png/webp），默认级别只是白烧 CPU；BEST_SPEED 对体积几乎没影响
        zip.setLevel(java.util.zip.Deflater.BEST_SPEED);

        List<ManifestPlace> manifestPlaces = new ArrayList<>(places.size());
        int writtenPhotos = 0;
        int missingPhotos = 0;

        for (Place place : places) {
            List<ManifestPhoto> entries = new ArrayList<>();
            List<MediaExportPhoto> photos = photosByPlace.getOrDefault(place.getId(), List.of());
            for (int i = 0; i < photos.size(); i++) {
                MediaExportPhoto photo = photos.get(i);
                String entryName = originalEntryName(place, photo, i + 1);
                try {
                    writePhoto(zip, entryName, photo.objectKey());
                    entries.add(new ManifestPhoto(entryName, photo.width(), photo.height(),
                            photo.bytes(), photo.takenAt(), true));
                    writtenPhotos++;
                } catch (PartialEntryException ex) {
                    // 已经开始写条目后连接断了：文件会以截断状态留在包里（zip 结构仍然完整）。
                    // 这种情况不能装作"这一张不存在"，所以照样写进清单，但标 complete=false。
                    missingPhotos++;
                    entries.add(new ManifestPhoto(entryName, photo.width(), photo.height(),
                            photo.bytes(), photo.takenAt(), false));
                    log.warn("导出写到一半中断 placeId={} photoId={} key={}: {}",
                            place.getId(), photo.id(), photo.objectKey(), ex.getCause().toString());
                } catch (Exception ex) {
                    // 还没开始写条目就失败了（404、media 报错）：这一张直接不进包
                    missingPhotos++;
                    log.warn("导出跳过一张照片 placeId={} photoId={} key={}: {}",
                            place.getId(), photo.id(), photo.objectKey(), ex.toString());
                }
            }
            manifestPlaces.add(ManifestPlace.from(place, entries));
        }

        writeManifest(zip, new Manifest(MANIFEST_VERSION,
                OffsetDateTime.now().withNano(0),
                new ManifestCounts(manifestPlaces.size(), writtenPhotos, missingPhotos),
                manifestPlaces));

        // finish 写中央目录；out 本身不能关，关了就轮不到容器收尾
        zip.finish();
        zip.flush();

        log.info("导出完成 places={} photos={} missing={}", manifestPlaces.size(), writtenPhotos, missingPhotos);
        return new Stats(manifestPlaces.size(), writtenPhotos, missingPhotos);
    }

    /* ---------- 数据来源 ---------- */

    /** 全部有效地点，按 id 升序：清单里同一批数据每次导出顺序一致，便于人眼 diff。 */
    private List<Place> loadPlaces() {
        return placeMapper.selectList(Wrappers.<Place>lambdaQuery()
                .isNull(Place::getDeletedAt)
                .orderByAsc(Place::getId));
    }

    /**
     * 先按"行内字段"筛（时间/地点/关键词/评分），再补两条集合级条件：
     * 每天多条（需要分组）与有照片（需要 media 的张数）。
     */
    private List<Place> applyFilters(List<Place> all, Filters filters,
                                    Map<Long, List<MediaExportPhoto>> photos) {
        if (filters == null || isEmpty(filters)) {
            return all;
        }

        // 与页面同一条顺序：base 先筛，multi 在 base 结果里算，
        // 这样"同一天多条"永远指"当前条件筛完之后还剩下多条"
        List<Place> narrowed = all.stream().filter(p -> matchesBase(p, filters)).toList();
        Set<LocalDate> multiDates = multiDates(narrowed);
        Set<String> flags = parseHas(filters.has());

        return narrowed.stream()
                .filter(p -> matchesHas(p, flags, photos.getOrDefault(p.getId(), List.of()).size(), multiDates))
                .toList();
    }

    private static boolean isEmpty(Filters f) {
        return f.year() == null && f.month() == null
                && blank(f.province()) && blank(f.city())
                && blank(f.keyword()) && blank(f.rating()) && blank(f.has());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean matchesBase(Place p, Filters f) {
        if (f.year() != null && (p.getVisitedOn() == null || p.getVisitedOn().getYear() != f.year())) {
            return false;
        }
        if (f.month() != null && (p.getVisitedOn() == null || p.getVisitedOn().getMonthValue() != f.month())) {
            return false;
        }
        if (!blank(f.province()) && !f.province().equals(p.getProvince())) {
            return false;
        }
        if (!blank(f.city()) && !f.city().equals(p.getCity())) {
            return false;
        }
        String keyword = f.keyword();
        if (!blank(keyword)) {
            String needle = keyword.toLowerCase(Locale.ROOT);
            boolean hit = Stream.of(p.getName(), p.getNote(), p.getCity(), p.getProvince())
                    .filter(Objects::nonNull)
                    .anyMatch(v -> v.toLowerCase(Locale.ROOT).contains(needle));
            if (!hit) {
                return false;
            }
        }
        String rating = f.rating();
        if (!blank(rating)) {
            Integer r = p.getRating();
            if ("none".equals(rating)) {
                return r == null;
            }
            if (r == null) {
                return false;
            }
            int min = switch (rating) {
                case "3" -> 3;
                case "4" -> 4;
                case "5" -> 5;
                default -> 0;
            };
            return "5".equals(rating) ? r == 5 : r >= min;
        }
        return true;
    }

    private static Set<LocalDate> multiDates(List<Place> places) {
        Map<LocalDate, Integer> counts = new HashMap<>();
        for (Place p : places) {
            if (p.getVisitedOn() != null) {
                counts.merge(p.getVisitedOn(), 1, Integer::sum);
            }
        }
        return counts.entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    private static Set<String> parseHas(String has) {
        if (blank(has)) {
            return Set.of();
        }
        return Arrays.stream(has.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    private static boolean matchesHas(Place p, Set<String> flags, int photoCount, Set<LocalDate> multiDates) {
        if (flags.isEmpty()) {
            return true;
        }
        for (String flag : flags) {
            switch (flag) {
                case "photo" -> {
                    if (photoCount <= 0) {
                        return false;
                    }
                }
                case "note" -> {
                    if (blank(p.getNote())) {
                        return false;
                    }
                }
                case "rated" -> {
                    if (p.getRating() == null) {
                        return false;
                    }
                }
                case "multi" -> {
                    if (p.getVisitedOn() == null || !multiDates.contains(p.getVisitedOn())) {
                        return false;
                    }
                }
                default -> {
                    // 未知标记忽略：宁可多导一条，也不要因为一个拼错的值导出空包
                }
            }
        }
        return true;
    }

    /**
     * 照片按地点分组。media 已经保证 {@code place_id ASC, id ASC}，这里再显式排一次：
     * 分组后的顺序决定 {@code _01/_02} 后缀，不能依赖"上游哪天改了排序"。
     */
    private Map<Long, List<MediaExportPhoto>> loadPhotoIndex() {
        List<MediaExportPhoto> all;
        try {
            all = mediaPhotoClient.allForExport();
        } catch (Exception ex) {
            // 不降级成空清单：那样会导出一个"地点都在、照片全无"的包，用户以为照片丢了
            log.error("取照片清单失败，导出中止: {}", ex.toString());
            throw new BizException(ErrorCode.INTERNAL_ERROR, "照片服务暂时不可用，导出已中止（未生成残缺包）");
        }
        if (all == null) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "照片服务返回空清单，导出已中止");
        }
        return all.stream()
                .filter(p -> p.placeId() != null)
                .sorted(Comparator.comparing(MediaExportPhoto::placeId)
                        .thenComparing(MediaExportPhoto::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.groupingBy(MediaExportPhoto::placeId, LinkedHashMap::new, Collectors.toList()));
    }

    /* ---------- 写 zip ---------- */

    /**
     * 写一张原图。**打开失败**（404 / media 报错）在任何条目创建之前抛出，调用方可以直接跳过；
     * **传输中断**则用 {@link PartialEntryException} 区分——那时条目已经存在，
     * 必须 {@code closeEntry()} 收尾（否则整个 zip 的 deflate 流会错位、解压直接失败），
     * 再由调用方把"截断"这件事写进清单。
     */
    private void writePhoto(ZipOutputStream zip, String entryName, String objectKey) throws IOException {
        if (objectKey == null || objectKey.isBlank()) {
            throw new IOException("objectKey 为空");
        }
        // 内部流接口返回的是 feign 的 Response：body 是活的输入流，不经过解码器、不进堆
        Response response = mediaPhotoClient.streamOriginal(objectKey, PHOTO_OPTIONS);
        if (response.status() != 200 || response.body() == null) {
            throw new IOException("media 返回 " + response.status());
        }
        zip.putNextEntry(new ZipEntry(entryName));
        try (InputStream in = response.body().asInputStream()) {
            in.transferTo(zip);
            zip.closeEntry();
        } catch (IOException ex) {
            zip.closeEntry();
            throw new PartialEntryException(ex);
        }
    }

    /** 条目已写入但内容不完整：这是"文件在、不能用"，与"文件不在"必须分开记。 */
    static final class PartialEntryException extends IOException {
        PartialEntryException(Throwable cause) {
            super(cause);
        }
    }

    /**
     * 清单直接写进 zip 条目，不先拼成 String：条目里是几百条元数据，量不大，但没有理由
     * 多留一份。{@code AUTO_CLOSE_TARGET} 必须关掉，否则 Jackson 写完会把整个 zip 关掉，
     * 后面无处写中央目录。
     */
    private void writeManifest(ZipOutputStream zip, Manifest manifest) throws IOException {
        zip.putNextEntry(new ZipEntry(MANIFEST_ENTRY));
        JsonGenerator generator = objectMapper.getFactory().createGenerator(zip);
        generator.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(generator, manifest);
        generator.flush();
        zip.closeEntry();
    }

    /**
     * 包内路径：{@code originals/p<地点id>/<到访日期>_<序号><扩展名>}，全 ASCII。
     *
     * <p>用地点 id 而不是地点名做目录，是为了让条目名在 GBK/UTF-8 两套解压器下都不可能乱码；
     * 人要靠名字找照片时查 {@code place.json} 里每条记录的 {@code photos[].file}。</p>
     *
     * <p>序号从 01 起、按 media 的 id 升序，所以同一地点多次导出时同一张照片的文件名稳定。</p>
     */
    String originalEntryName(Place place, MediaExportPhoto photo, int index) {
        String date = place.getVisitedOn() == null ? "unknown-date" : place.getVisitedOn().toString();
        return ORIGINALS_PREFIX + "p" + place.getId() + "/" + date + "_" + String.format("%02d", index)
                + extensionOf(photo.objectKey());
    }

    /** 只保留最后一个点后面的小写扩展名，且必须像扩展名；其余情况返回空串（不带扩展名也能打开）。 */
    private String extensionOf(String objectKey) {
        if (objectKey == null) {
            return "";
        }
        int dot = objectKey.lastIndexOf('.');
        if (dot < 0 || dot == objectKey.length() - 1) {
            return "";
        }
        String ext = objectKey.substring(dot).toLowerCase();
        return SAFE_EXT.matcher(ext).matches() ? ext : "";
    }

    /* ---------- 清单结构（record 直接就是 JSON 形状） ---------- */

    public record Stats(int places, int photos, int missingPhotos) {
    }

    public record Manifest(int version, OffsetDateTime exportedAt, ManifestCounts counts,
                           List<ManifestPlace> places) {
    }

    /** {@code missingPhotos} 单列一格：它让"库里 5 张、包里 4 张"这件事一眼可见，而不是要人去数。 */
    public record ManifestCounts(int places, int photos, int missingPhotos) {
    }

    public record ManifestPlace(Long id, String name, BigDecimal lng, BigDecimal lat,
                                BigDecimal lngWgs, BigDecimal latWgs, String adcode,
                                String province, String city, LocalDate visitedOn, Integer rating,
                                String note, OffsetDateTime createdAt, OffsetDateTime updatedAt,
                                List<ManifestPhoto> photos) {

        static ManifestPlace from(Place place, List<ManifestPhoto> photos) {
            return new ManifestPlace(place.getId(), place.getName(), place.getLng(), place.getLat(),
                    place.getLngWgs(), place.getLatWgs(), place.getAdcode(), place.getProvince(),
                    place.getCity(), place.getVisitedOn(), place.getRating(), place.getNote(),
                    place.getCreatedAt(), place.getUpdatedAt(), photos);
        }
    }

    /**
     * {@code file} 是包内相对路径，解压后直接照着找；其余字段是原图的真实属性。
     *
     * <p>{@code complete=false} 只在"传到一半断了"时出现：文件在包里，但内容是截断的。
     * 标出来比悄悄跳过更诚实——恢复数据的人需要知道这一张要重找原图。</p>
     */
    public record ManifestPhoto(String file, Integer width, Integer height, Long bytes,
                                OffsetDateTime takenAt, boolean complete) {
    }
}

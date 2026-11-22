package com.hc.lifemap.place.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.client.MediaExportPhoto;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.dto.ExportPreviewVO;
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
import java.nio.charset.StandardCharsets;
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
 * 全量导出（P6-T02 / B1）：一个自解释的档案包，流式写出。
 *
 * <p>包内分四层：{@code index.html}（离线画廊）、{@code data/}（清单与表格）、
 * {@code photos/}（原图，按 年/月/日期_序号_地点 分组）、{@code thumbs/}（480px 缩略图，
 * 与 photos 同构）。路径规则全部收在 {@link ExportLayout} 里，本类只负责"按快照把字节写出去"。</p>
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
 * <p><b>目录用中文、文件名不用</b>：目录是给人扫的，
 * {@code photos/2026/2026-10/2026-10-03_01_清水寺/} 一眼就是"那天第一站"；
 * 文件名是给手机、NAS、网盘搬的，{@code 2026-10-03_0940-001.jpg} 在任何语言环境下
 * 都按时间排。条目名一律 UTF-8（EFS 标记由 JDK 自动置），老解压器显示乱码时，
 * 包内 {@code README.md} 给了处理办法。</p>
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
        PhotoIndex index = loadPhotoIndex();
        return new Plan(applyFilters(all, filters, index.byPlace()), index.byPlace(), index.unassigned());
    }

    /** 导出筛选条件；全部为 null / 空表示全量导出。字段名与前端 query 一一对应。 */
    public record Filters(Integer year, Integer month, String province, String city,
                          String keyword, String rating, String has) {
    }

    /**
     * 预演：把 {@link #prepare(Filters)} 的快照整理成"人类能看懂的分组"。
     *
     * <p>不读盘、不写盘、不改状态。它存在的唯一理由是让用户在下载前看到
     * "哪些年、哪几次到访、多少张、大约多大"，而不是下载完再解压着数。</p>
     *
     * <p>分组键是 <b>年-月-城市</b>，与包内目录同源：分组里每条的 {@code folder}
     * 直接取 {@link ExportLayout} 的结果，前端不再自己拼日期规则——拼错一次，
     * 预览里的路径就和真包里的不一样了。</p>
     */
    public ExportPreviewVO preview(Filters filters) {
        Plan plan = prepare(filters);
        Map<Long, Integer> daySequences = ExportLayout.daySequences(plan.places());
        OffsetDateTime now = OffsetDateTime.now().withNano(0);

        int missingThumbs = 0;
        int withoutPhotos = 0;
        for (Place place : plan.places()) {
            List<MediaExportPhoto> photos = plan.photosByPlace().getOrDefault(place.getId(), List.of());
            if (photos.isEmpty()) {
                withoutPhotos++;
            }
            missingThumbs += (int) photos.stream()
                    .filter(photo -> photo.thumbKey() == null || photo.thumbKey().isBlank())
                    .count();
        }

        Map<String, List<Place>> byGroup = plan.places().stream()
                .collect(Collectors.groupingBy(ExportService::groupKey, LinkedHashMap::new, Collectors.toList()));
        List<ExportPreviewVO.GroupVO> groups = byGroup.entrySet().stream()
                .sorted(Comparator
                        .comparing((Map.Entry<String, List<Place>> entry) -> entry.getValue().get(0).getVisitedOn(),
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(entry -> blankToEmpty(entry.getValue().get(0).getCity())))
                .map(entry -> groupOf(entry.getKey(), entry.getValue(), plan, daySequences))
                .toList();

        long originals = plan.originalBytes();
        long thumbs = plan.photoCount() * THUMB_ESTIMATE_BYTES;
        List<String> warnings = new ArrayList<>();
        if (plan.unassignedPhotos() > 0) {
            warnings.add("有 " + plan.unassignedPhotos() + " 张照片还没挂到地点（导入确认之前），这次不会进包。");
        }
        if (missingThumbs > 0) {
            warnings.add("其中 " + missingThumbs + " 张没有缩略图，画廊会直接加载原图，滚动会慢一些。");
        }
        if (withoutPhotos > 0) {
            warnings.add("有 " + withoutPhotos + " 处记录没有照片，包里只会有记录本身。");
        }

        return new ExportPreviewVO(ExportLayout.SCHEMA_VERSION, now,
                new ExportPreviewVO.Counts(plan.places().size(), plan.photoCount(),
                        plan.unassignedPhotos(), missingThumbs),
                new ExportPreviewVO.Sizes(originals, thumbs, originals + thumbs),
                groups, warnings);
    }

    /** 年-月-城市；缺日期用 {@code 0000-00} 占位（只用于分组，排序另外按日期 nullsLast）。 */
    private static String groupKey(Place place) {
        LocalDate date = place.getVisitedOn();
        String month = date == null ? "0000-00" : String.format("%04d-%02d", date.getYear(), date.getMonthValue());
        return month + "|" + blankToEmpty(place.getCity());
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value;
    }

    private ExportPreviewVO.GroupVO groupOf(String key, List<Place> groupPlaces, Plan plan,
                                            Map<Long, Integer> daySequences) {
        List<ExportPreviewVO.ItemVO> items = new ArrayList<>(groupPlaces.size());
        int photos = 0;
        long bytes = 0;
        for (Place place : groupPlaces) {
            int daySeq = daySequences.getOrDefault(place.getId(), 1);
            List<MediaExportPhoto> list = plan.photosByPlace().getOrDefault(place.getId(), List.of());
            items.add(new ExportPreviewVO.ItemVO(place.getId(), place.getName(), place.getCity(),
                    ExportLayout.placeFolder(place, daySeq), place.getVisitedOn(), daySeq,
                    list.size(), place.getRating(), place.getNote()));
            photos += list.size();
            bytes += list.stream().mapToLong(photo -> photo.bytes() == null ? 0 : photo.bytes()).sum();
        }
        Place first = groupPlaces.get(0);
        LocalDate date = first.getVisitedOn();
        return new ExportPreviewVO.GroupVO(key, date == null ? null : date.getYear(),
                date == null ? null : date.getMonthValue(), first.getCity(),
                groupPlaces.size(), photos, bytes, items);
    }

    /** 缩略图字节数的经验值：480px webp 通常 30–60KB，取中间值给"预计体积"用。 */
    private static final long THUMB_ESTIMATE_BYTES = 45_000;

    /**
     * 导出快照：一次请求内不变，写完即弃。
     *
     * <p>{@code unassignedPhotos} 是"还没挂到任何地点"的照片数。它们不进包（包按地点组织），
     * 但必须被数出来：回执里写「跳过 3 张」比让用户以为照片丢了要好。</p>
     */
    public record Plan(List<Place> places, Map<Long, List<MediaExportPhoto>> photosByPlace,
                       int unassignedPhotos) {

        /**
         * 本次真正要写进包的照片数。
         *
         * <p>按 {@code places} 求和而不是把 {@code photosByPlace} 全加起来：筛选导出时
         * 索引里还留着没被选中的地点的照片，直接求和会让回执写着「1,286 张」而包里只有 179 张。</p>
         */
        public int photoCount() {
            return places.stream().mapToInt(place -> photosByPlace.getOrDefault(place.getId(), List.of()).size()).sum();
        }

        /** 原图总字节数，用于"预计体积"。缩略图另算，量级差两个数量级。 */
        public long originalBytes() {
            return places.stream()
                    .flatMap(place -> photosByPlace.getOrDefault(place.getId(), List.of()).stream())
                    .mapToLong(photo -> photo.bytes() == null ? 0 : photo.bytes())
                    .sum();
        }
    }

    /** 按快照写 zip；包名用默认值，供 {@link #writeArchive(OutputStream)} 与测试使用。 */
    public Stats write(Plan plan, OutputStream out) throws IOException {
        return write(plan, ExportLayout.DEFAULT_ROOT, out);
    }

    /**
     * 按快照写 zip。此时响应头通常已经发出，所以单张照片的失败只能跳过、不能改状态码。
     *
     * <p><b>写包顺序</b>：照片逐张流式写（堆里只有一个复制缓冲），随后画廊、说明书，
     * 清单最后。清单必须最后写，它的 {@code photos[].file} 才能与包里真实存在的条目
     * 逐一对应——先写清单等于"先许愿、再可能落空"。</p>
     *
     * <p><b>同一地点的照片按 media 的 id 升序</b>（{@link #loadPhotoIndex()} 保证），
     * 文件名里的三位序号、清单顺序、CSV 行号三者同源，不会各排各的。</p>
     *
     * @param root 解压后建议的文件夹名（即 zip 文件名去后缀），写进清单与说明书
     */
    public Stats write(Plan plan, String root, OutputStream out) throws IOException {
        List<Place> places = plan.places();
        Map<Long, List<MediaExportPhoto>> photosByPlace = plan.photosByPlace();
        Map<Long, Integer> daySequences = ExportLayout.daySequences(places);

        ZipOutputStream zip = new ZipOutputStream(out);
        // 照片本身已经压过（jpg/png/webp），默认级别只是白烧 CPU；BEST_SPEED 对体积几乎没影响
        zip.setLevel(java.util.zip.Deflater.BEST_SPEED);

        List<ManifestPlace> manifestPlaces = new ArrayList<>(places.size());
        int writtenPhotos = 0;
        int writtenThumbs = 0;
        int missingPhotos = 0;
        // 表头占第 1 行，所以第一张照片是第 2 行；画廊右侧显示的"第 N 行"就是它
        int csvRow = 1;

        for (Place place : places) {
            String folder = ExportLayout.placeFolder(place, daySequences.getOrDefault(place.getId(), 1));
            List<MediaExportPhoto> photos = photosByPlace.getOrDefault(place.getId(), List.of());
            List<ManifestPhoto> entries = new ArrayList<>(photos.size());
            for (int i = 0; i < photos.size(); i++) {
                MediaExportPhoto photo = photos.get(i);
                String entryName = folder + "/" + ExportLayout.photoFile(photo, place.getVisitedOn(), i + 1);
                boolean complete = true;
                try {
                    writePhoto(zip, entryName, photo.objectKey());
                    writtenPhotos++;
                } catch (PartialEntryException ex) {
                    // 已经开始写条目后连接断了：文件会以截断状态留在包里（zip 结构仍然完整）。
                    // 这种情况不能装作"这一张不存在"，所以照样写进清单，但标 complete=false。
                    complete = false;
                    missingPhotos++;
                    log.warn("导出写到一半中断 placeId={} photoId={} key={}: {}",
                            place.getId(), photo.id(), photo.objectKey(), ex.getCause().toString());
                } catch (Exception ex) {
                    // 还没开始写条目就失败了（404、media 报错）：这一张直接不进包，也不进清单
                    missingPhotos++;
                    log.warn("导出跳过一张照片 placeId={} photoId={} key={}: {}",
                            place.getId(), photo.id(), photo.objectKey(), ex.toString());
                    continue;
                }
                // 缩略图只在原图真正进包之后写：原图都截断了，配一张好的缩略图只会误导人
                String thumbEntry = null;
                if (complete) {
                    String thumbFile = ExportLayout.thumbFile(photo, place.getVisitedOn(), i + 1);
                    String candidate = thumbFile == null ? null
                            : ExportLayout.thumbsFolderOf(folder) + "/" + thumbFile;
                    if (candidate != null && writeOptionalPhoto(zip, candidate, photo.thumbKey())) {
                        thumbEntry = candidate;
                        writtenThumbs++;
                    }
                }
                entries.add(new ManifestPhoto(entryName, thumbEntry, photo.width(), photo.height(),
                        photo.bytes(), photo.takenAt(), photo.takenAtSource(), complete, ++csvRow));
            }
            ManifestPlace manifestPlace = ManifestPlace.from(place, folder, entries);
            manifestPlaces.add(manifestPlace);
            // 单个文件夹的自我说明：把 photos/2026/2026-10/2026-10-03_01_西湖/ 整个拷给别人时，
            // 它自己就能说清"这是哪、什么时候、几张"，不必带上 200MB 的整包
            writeText(zip, folder + "/" + ExportLayout.PLACE_INFO_FILE,
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifestPlace));
        }

        Manifest manifest = new Manifest(ExportLayout.SCHEMA_VERSION, root, OffsetDateTime.now().withNano(0),
                new ManifestCounts(manifestPlaces.size(), writtenPhotos, missingPhotos, plan.unassignedPhotos()),
                manifestPlaces);

        // 画廊的数据与清单同源：直接嵌进 index.html，而不是让它去 fetch ——
        // file:// 下 fetch 会被 CORS 拦掉，双击打开的档案必须是零请求的。
        writeText(zip, ExportLayout.GALLERY_ENTRY, ExportDocs.gallery(manifestJson(manifest)));
        writeText(zip, ExportLayout.README_ENTRY, ExportDocs.readme(manifest, plan.originalBytes()));
        writeText(zip, ExportLayout.CSV_ENTRY, ExportDocs.photosCsv(manifest));
        writeState(zip, manifest, plan);
        writeManifest(zip, ExportLayout.MANIFEST_ENTRY, manifest);

        // finish 写中央目录；out 本身不能关，关了就轮不到容器收尾
        zip.finish();
        zip.flush();

        log.info("导出完成 places={} photos={} thumbs={} missing={} unassigned={}",
                manifestPlaces.size(), writtenPhotos, writtenThumbs, missingPhotos, plan.unassignedPhotos());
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
    private PhotoIndex loadPhotoIndex() {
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
        Map<Long, List<MediaExportPhoto>> byPlace = all.stream()
                .filter(p -> p.placeId() != null)
                .sorted(Comparator.comparing(MediaExportPhoto::placeId)
                        .thenComparing(MediaExportPhoto::id, Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.groupingBy(MediaExportPhoto::placeId, LinkedHashMap::new, Collectors.toList()));
        // 还没挂到地点的照片（导入中途、确认之前）不进包，但要数出来告诉用户跳过了几张
        int unassigned = (int) all.stream().filter(p -> p.placeId() == null).count();
        return new PhotoIndex(byPlace, unassigned);
    }

    /** 照片索引：按地点分好组的清单 + 没挂地点的张数。 */
    private record PhotoIndex(Map<Long, List<MediaExportPhoto>> byPlace, int unassigned) {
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

    /**
     * 写一张派生图（缩略图）。失败只记日志并返回 {@code false}。
     *
     * <p>缩略图是"锦上添花"：缺一张不该让整包失败，也不该把一张原图已经进包的照片
     * 从清单里抹掉——那会让用户以为照片丢了。调用方拿返回值决定清单里 {@code thumb} 写不写。</p>
     */
    private boolean writeOptionalPhoto(ZipOutputStream zip, String entryName, String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        try {
            writePhoto(zip, entryName, key);
            return true;
        } catch (PartialEntryException ex) {
            // 条目已开、内容截断：这个缩略图坏了，但 zip 结构没坏，画廊 onerror 会跳过它
            log.warn("缩略图传输中断 key={}: {}", key, ex.getCause().toString());
            return false;
        } catch (Exception ex) {
            log.warn("缩略图跳过 key={}: {}", key, ex.toString());
            return false;
        }
    }

    /** 条目已写入但内容不完整：这是"文件在、不能用"，与"文件不在"必须分开记。 */
    static final class PartialEntryException extends IOException {
        PartialEntryException(Throwable cause) {
            super(cause);
        }
    }

    /**
     * 清单与小文本条目都走这里：先拼成字符串，再一次性写进 zip。
     *
     * <p>{@code place.json} 与 {@code index.html} 内嵌的数据必须是**同一份字节**——
     * 分别序列化两次，就等于给"清单说 A、画廊显示 B"留了一个口子。文件是几百 KB 量级，
     * 多留一份字符串远比两套序列化便宜。</p>
     */
    private void writeManifest(ZipOutputStream zip, String entryName, Manifest manifest) throws IOException {
        writeText(zip, entryName, manifestJson(manifest));
    }

    /** 清单的字符串形态：既写进 {@code data/place.json}，也内嵌进 {@code index.html}。 */
    private String manifestJson(Manifest manifest) throws IOException {
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
    }

    /** 一个小文本条目（画廊、说明书）：UTF-8 写入。 */
    private void writeText(ZipOutputStream zip, String entryName, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /**
     * 本次导出的基线：哪些地点、哪些照片已经进过包。
     *
     * <p>它的用途是**下次**——"自上次导出以来新增了什么"必须有个可比对的锚点，
     * 而人不会记得上次导到哪。存 id 而不是时间戳：时间戳只能回答"什么时候导的"，
     * 回答不了"这两条记录当时在不在"，而删除与改日期都会让时间戳说谎。</p>
     *
     * <p>这一版只写基线、还**不支持**{@code since=} 增量导出（照片的创建时间还没进
     * 导出清单）。写而不读，比写一个半准的增量语义强。</p>
     */
    private void writeState(ZipOutputStream zip, Manifest manifest, Plan plan) throws IOException {
        List<Long> photoIds = plan.places().stream()
                .flatMap(place -> plan.photosByPlace().getOrDefault(place.getId(), List.of()).stream())
                .map(MediaExportPhoto::id)
                .toList();
        ExportState state = new ExportState(1, manifest.root(), manifest.exportedAt(), manifest.counts(),
                plan.places().stream().map(Place::getId).toList(), photoIds);
        writeText(zip, ExportLayout.STATE_ENTRY,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(state));
    }

    /* ---------- 清单结构（record 直接就是 JSON 形状） ---------- */

    /** 导出基线（{@code data/export-state.json}），供日后比对"新增了什么"。 */
    public record ExportState(int version, String root, OffsetDateTime exportedAt, ManifestCounts counts,
                              List<Long> placeIds, List<Long> photoIds) {
    }

    public record Stats(int places, int photos, int missingPhotos) {
    }

    /**
     * 清单根对象。
     *
     * @param root 解压后建议的文件夹名（zip 文件名去后缀）。条目本身不带这个前缀，
     *             否则解压工具会给出 {@code lifemap-export-x/lifemap-export-x/...} 的双层目录
     */
    public record Manifest(int version, String root, OffsetDateTime exportedAt, ManifestCounts counts,
                           List<ManifestPlace> places) {
    }

    /**
     * {@code missingPhotos} 单列一格：它让"库里 5 张、包里 4 张"这件事一眼可见，而不是要人去数。
     * {@code unassigned} 是还没挂到地点的照片（导入确认之前），它们不进包也不该被当成丢件。
     */
    public record ManifestCounts(int places, int photos, int missingPhotos, int unassigned) {
    }

    public record ManifestPlace(Long id, String name, BigDecimal lng, BigDecimal lat,
                                BigDecimal lngWgs, BigDecimal latWgs, String adcode,
                                String province, String city, LocalDate visitedOn, Integer rating,
                                String note, OffsetDateTime createdAt, OffsetDateTime updatedAt,
                                String folder, List<ManifestPhoto> photos) {

        static ManifestPlace from(Place place, String folder, List<ManifestPhoto> photos) {
            return new ManifestPlace(place.getId(), place.getName(), place.getLng(), place.getLat(),
                    place.getLngWgs(), place.getLatWgs(), place.getAdcode(), place.getProvince(),
                    place.getCity(), place.getVisitedOn(), place.getRating(), place.getNote(),
                    place.getCreatedAt(), place.getUpdatedAt(), folder, photos);
        }
    }

    /**
     * {@code file} 是包内相对路径，解压后直接照着找；其余字段是原图的真实属性。
     *
     * <p>{@code complete=false} 只在"传到一半断了"时出现：文件在包里，但内容是截断的。
     * 标出来比悄悄跳过更诚实——恢复数据的人需要知道这一张要重找原图。</p>
     *
     * <p>{@code csvRow} 是这张照片在 {@code data/photos.csv} 里的行号（表头算第 1 行）。
     * 存进清单是为了让画廊能说"看第 87 行"——两处各算一次，迟早错位。</p>
     *
     * <p>{@code thumb} 为 null 表示这张没有缩略图（老照片回填之前、或者缩略图取不到）。
     * 画廊会回落到原图，慢一点，但不会打不开。</p>
     */
    public record ManifestPhoto(String file, String thumb, Integer width, Integer height, Long bytes,
                                OffsetDateTime takenAt, String takenAtSource, boolean complete, int csvRow) {
    }
}

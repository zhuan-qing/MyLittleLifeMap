package com.hc.lifemap.place.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hc.lifemap.place.client.MediaExportPhoto;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.dto.ExportPreviewVO;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceMapper;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 导出包的结构测试：解压后能不能自洽，而不是"zip 能不能生成"。
 *
 * <p>这一层验四件事：</p>
 * <ol>
 *   <li>目录与文件名按 {@link ExportLayout} 的规则落位（同日多站、缺日期、非法字符都覆盖）；</li>
 *   <li>清单最后写，所以 {@code photos[].file} 必须与包里真实条目逐一对应；</li>
 *   <li>单张取不到 → 跳过并计数，其余照常；缩略图取不到 → 只影响那一张的 {@code thumb}；</li>
 *   <li>画廊与说明书自解释：数据已内嵌、不联网，且不会被地点名里的 {@code </script>} 打断。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class ExportServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private static final String MANIFEST = "data/place.json";

    @Mock
    private PlaceMapper placeMapper;

    @Mock
    private MediaPhotoClient mediaPhotoClient;

    private ExportService newService() {
        return new ExportService(placeMapper, mediaPhotoClient, MAPPER);
    }

    private static Place place(long id, String name, LocalDate visited) {
        Place p = new Place();
        p.setId(id);
        p.setName(name);
        p.setLng(new BigDecimal("120.148871"));
        p.setLat(new BigDecimal("30.247482"));
        p.setLngWgs(new BigDecimal("120.144148"));
        p.setLatWgs(new BigDecimal("30.249794"));
        p.setAdcode("330106");
        p.setProvince("浙江省");
        p.setCity("杭州市");
        p.setVisitedOn(visited);
        p.setRating(5);
        p.setNote("断桥人太多");
        p.setCreatedAt(OffsetDateTime.parse("2026-11-16T20:00:00+08:00"));
        p.setUpdatedAt(OffsetDateTime.parse("2026-11-16T20:00:00+08:00"));
        return p;
    }

    /** 拍摄时间固定 12:57，所以文件名里的时分就是 {@code 1257}，断言不必自己算。 */
    private static MediaExportPhoto photo(long id, long placeId, String key) {
        return new MediaExportPhoto(id, placeId, key, null, 1280, 800, 993_868L,
                OffsetDateTime.parse("2026-11-16T12:57:00+08:00"), "exif");
    }

    private static MediaExportPhoto withThumb(MediaExportPhoto photo, String thumbKey) {
        return new MediaExportPhoto(photo.id(), photo.placeId(), photo.objectKey(), thumbKey,
                photo.width(), photo.height(), photo.bytes(), photo.takenAt(), photo.takenAtSource());
    }

    /** 造一个 feign 的 200 响应，body 是活的输入流（与真实 media 返回同形）。 */
    private static Response streamOf(byte[] bytes) {
        return streamOf(new java.io.ByteArrayInputStream(bytes));
    }

    private static Response streamOf(java.io.InputStream body) {
        Request request = Request.create(Request.HttpMethod.GET, "/internal/photos/stream", Map.of(),
                null, StandardCharsets.UTF_8, null);
        return Response.builder()
                .status(200)
                .reason("OK")
                .request(request)
                .headers(Map.of())
                .body(body, null)
                .build();
    }

    /** 读回来：条目名 → 内容。顺序保留，便于断言清单在最后。 */
    private static Map<String, byte[]> unzip(byte[] archive) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    private static String text(Map<String, byte[]> entries, String name) {
        return new String(entries.get(name), StandardCharsets.UTF_8);
    }

    /** 吐出前几个字节就断：模拟"图传到一半连接没了"（feign 的 body 流是活的，能这么造）。 */
    private static final class FailingStream extends java.io.InputStream {
        private final byte[] head;
        private int pos;

        FailingStream(byte[] head) {
            this.head = head;
        }

        @Override
        public int read() throws IOException {
            if (pos < head.length) {
                return head[pos++] & 0xff;
            }
            throw new IOException("connection reset");
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (pos >= head.length) {
                throw new IOException("connection reset");
            }
            int n = Math.min(len, head.length - pos);
            System.arraycopy(head, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    @Test
    @DisplayName("正常导出：原图按 年/月/日期_序号_地点 落位，清单逐条对应")
    void writesOriginalsAndManifest() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(
                place(1, "西湖", LocalDate.of(2026, 10, 3)),
                place(2, "灵隐寺", LocalDate.of(2026, 11, 16))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                photo(11, 1, "originals/2026/11/aaa.png"),
                photo(12, 1, "originals/2026/11/bbb.jpg"),
                photo(21, 2, "originals/2026/11/ccc.webp")));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/aaa.png"), any()))
                .thenReturn(streamOf(new byte[]{1, 2, 3}));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/bbb.jpg"), any()))
                .thenReturn(streamOf(new byte[]{4, 5}));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/ccc.webp"), any()))
                .thenReturn(streamOf(new byte[]{6}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExportService.Stats stats = newService().writeArchive(out);

        assertEquals(2, stats.places());
        assertEquals(3, stats.photos());
        assertEquals(0, stats.missingPhotos());

        Map<String, byte[]> entries = unzip(out.toByteArray());
        assertTrue(entries.containsKey(MANIFEST), "清单必须在包里");
        String west = "photos/2026/2026-10/2026-10-03_01_西湖/";
        assertEquals(3, entries.get(west + "2026-10-03_1257-001.png").length);
        assertEquals(2, entries.get(west + "2026-10-03_1257-002.jpg").length);
        assertEquals(1, entries.get("photos/2026/2026-11/2026-11-16_01_灵隐寺/2026-11-16_1257-001.webp").length);
        assertEquals(MANIFEST, new ArrayList<>(entries.keySet()).get(entries.size() - 1),
                "清单最后写，所以它反映的是包里真实存在的文件");
        assertTrue(entries.containsKey("index.html"), "离线画廊必须在包里");
        assertTrue(entries.containsKey("README.md"), "说明书必须在包里");
    }

    @Test
    @DisplayName("清单内容：中文原名、两套坐标、日期、包内路径与行号都在，时间是 ISO 字符串")
    void manifestIsReadable() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport())
                .thenReturn(List.of(photo(11, 1, "originals/2026/11/aaa.png")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{9}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);

        JsonNode manifest = MAPPER.readTree(unzip(out.toByteArray()).get(MANIFEST));
        assertEquals(2, manifest.get("version").asInt());
        assertEquals("lifemap-export", manifest.get("root").asText());
        assertEquals(1, manifest.get("counts").get("places").asInt());
        assertEquals(1, manifest.get("counts").get("photos").asInt());
        assertEquals(0, manifest.get("counts").get("missingPhotos").asInt());
        assertEquals(0, manifest.get("counts").get("unassigned").asInt());

        JsonNode west = manifest.get("places").get(0);
        assertEquals("西湖", west.get("name").asText());
        assertEquals("330106", west.get("adcode").asText());
        assertEquals("2026-10-03", west.get("visitedOn").asText());
        assertEquals(120.144148, west.get("lngWgs").asDouble(), 1e-9);
        assertEquals("2026-11-16T20:00:00+08:00", west.get("createdAt").asText(),
                "时间戳必须是带偏移的字符串，不能是 epoch 数字");
        assertEquals("photos/2026/2026-10/2026-10-03_01_西湖", west.get("folder").asText());

        JsonNode firstPhoto = west.get("photos").get(0);
        assertEquals("photos/2026/2026-10/2026-10-03_01_西湖/2026-10-03_1257-001.png",
                firstPhoto.get("file").asText());
        assertEquals(1280, firstPhoto.get("width").asInt());
        assertEquals(993_868L, firstPhoto.get("bytes").asLong());
        assertEquals("exif", firstPhoto.get("takenAtSource").asText());
        assertEquals(2, firstPhoto.get("csvRow").asInt(), "表头占第 1 行，第一张照片是第 2 行");
    }

    @Test
    @DisplayName("单张取不到：跳过这一张、missingPhotos 记 1，其余照片与清单照常")
    void skipsMissingPhotoButKeepsArchive() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                photo(11, 1, "originals/2026/11/aaa.png"),
                photo(12, 1, "originals/2026/11/gone.png")));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/aaa.png"), any()))
                .thenReturn(streamOf(new byte[]{1}));
        Request request = Request.create(Request.HttpMethod.GET, "/internal/photos/stream", Map.of(),
                null, StandardCharsets.UTF_8, null);
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/gone.png"), any()))
                .thenThrow(FeignException.errorStatus("streamOriginal",
                        Response.builder().status(404).reason("Not Found").request(request)
                                .headers(Map.of()).build()));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExportService.Stats stats = newService().writeArchive(out);

        assertEquals(1, stats.photos());
        assertEquals(1, stats.missingPhotos());

        Map<String, byte[]> entries = unzip(out.toByteArray());
        String folder = "photos/2026/2026-10/2026-10-03_01_西湖/";
        assertTrue(entries.containsKey(folder + "2026-10-03_1257-001.png"));
        assertFalse(entries.containsKey(folder + "2026-10-03_1257-002.png"), "取不到的那张不进包");

        JsonNode manifest = MAPPER.readTree(entries.get(MANIFEST));
        assertEquals(1, manifest.get("counts").get("missingPhotos").asInt());
        assertEquals(1, manifest.get("places").get(0).get("photos").size(),
                "清单里的照片列表必须与包里真实文件一致");
    }

    @Test
    @DisplayName("传到一半断了：条目留下但标 complete=false，zip 结构仍是完整的")
    void truncatedTransferIsMarkedIncomplete() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport())
                .thenReturn(List.of(photo(11, 1, "originals/2026/11/half.png")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new FailingStream(new byte[]{1, 2, 3})));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExportService.Stats stats = newService().writeArchive(out);

        assertEquals(0, stats.photos(), "没写完的不算成功");
        assertEquals(1, stats.missingPhotos());

        Map<String, byte[]> entries = unzip(out.toByteArray());
        assertTrue(entries.containsKey("photos/2026/2026-10/2026-10-03_01_西湖/2026-10-03_1257-001.png"),
                "条目已经开了，zip 里就会留下它");
        JsonNode manifest = MAPPER.readTree(entries.get(MANIFEST));
        JsonNode photoNode = manifest.get("places").get(0).get("photos").get(0);
        assertFalse(photoNode.get("complete").asBoolean(), "截断的那张必须标成不完整");
    }

    @Test
    @DisplayName("照片清单拿不到：整包失败（BizException），不产出残缺包")
    void mediaIndexFailureAbortsExport() {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenThrow(new RuntimeException("connection refused"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BizException ex = assertThrows(BizException.class, () -> newService().writeArchive(out));

        assertEquals(50000, ex.errorCode().code());
        assertEquals(0, out.size(), "失败时一个字节都不该写给客户端");
    }

    @Test
    @DisplayName("没有照片的地点：清单里 photos 是空数组，不是缺字段")
    void placeWithoutPhotosStillListed() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(3, "没有照片的地方", null)));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExportService.Stats stats = newService().writeArchive(out);

        assertEquals(1, stats.places());
        assertEquals(0, stats.photos());
        JsonNode manifest = MAPPER.readTree(unzip(out.toByteArray()).get(MANIFEST));
        assertTrue(manifest.get("places").get(0).get("photos").isArray());
        assertEquals(0, manifest.get("places").get(0).get("photos").size());
        assertEquals("photos/未标注日期/未标注日期_没有照片的地方",
                manifest.get("places").get(0).get("folder").asText(),
                "缺日期不能因为这个 null 把记录挤出清单，也不能编一个假日期");
    }

    @Test
    @DisplayName("命名规则：日期打头、三位序号、扩展名照原 key；无扩展名就留空")
    void photoFileKeepsChronologicalOrder() {
        Place p = place(12, "西湖", LocalDate.of(2026, 10, 3));
        assertEquals("photos/2026/2026-10/2026-10-03_01_西湖", ExportLayout.placeFolder(p, 1));
        assertEquals("thumbs/2026/2026-10/2026-10-03_01_西湖",
                ExportLayout.thumbsFolderOf(ExportLayout.placeFolder(p, 1)));
        assertEquals("2026-10-03_1257-001.png",
                ExportLayout.photoFile(photo(1, 12, "originals/2026/11/uuid.png"), p.getVisitedOn(), 1));
        assertEquals("2026-10-03_1257-007.jpg",
                ExportLayout.photoFile(photo(7, 12, "originals/2026/11/uuid.jpg"), p.getVisitedOn(), 7));
        // 没有扩展名 / 扩展名不像扩展名时留空，宁可不带后缀也不要拼出半个文件名
        assertEquals("2026-10-03_1257-001",
                ExportLayout.photoFile(photo(1, 12, "originals/2026/11/noext"), p.getVisitedOn(), 1));
        assertEquals("2026-10-03_1257-001",
                ExportLayout.photoFile(photo(1, 12, "originals/2026/11/x.verylongext"), p.getVisitedOn(), 1));
    }

    @Test
    @DisplayName("缺拍摄时间：文件名是 no-time，排在当天末尾（字母 > 数字），不假装成 00:00")
    void photoWithoutTimeSortsLast() {
        MediaExportPhoto noTime = new MediaExportPhoto(1L, 12L, "originals/a.jpg", null,
                100, 100, 1L, null, null);
        assertEquals("2026-10-03_no-time-001.jpg", ExportLayout.photoFile(noTime, LocalDate.of(2026, 10, 3), 1));
        // 字符串排序就是文件夹里的真实顺序："2026-10-03_0940" < "2026-10-03_no-time"
        assertTrue("2026-10-03_0940-001.jpg".compareTo("2026-10-03_no-time-001.jpg") < 0);
    }

    @Test
    @DisplayName("同日多站：按记录顺序给 01/02，不靠地名排序")
    void sameDayPlacesAreNumbered() {
        Place first = place(1, "清水寺", LocalDate.of(2026, 10, 3));
        Place second = place(2, "伏见稻荷", LocalDate.of(2026, 10, 3));
        Map<Long, Integer> seq = ExportLayout.daySequences(List.of(first, second));

        assertEquals(1, seq.get(1L));
        assertEquals(2, seq.get(2L));
        assertEquals("photos/2026/2026-10/2026-10-03_02_伏见稻荷", ExportLayout.placeFolder(second, seq.get(2L)));
    }

    @Test
    @DisplayName("地点名清洗：非法字符变空格、压空白、超长截断、空了给占位")
    void placeNameIsSanitizedForFolders() {
        assertEquals("西湖", ExportLayout.safeName("西湖"));
        assertEquals("A B", ExportLayout.safeName("A/B"));
        assertEquals("A B", ExportLayout.safeName("  A    B  "));
        assertEquals(ExportLayout.UNKNOWN_NAME, ExportLayout.safeName("   "));
        assertEquals(ExportLayout.UNKNOWN_NAME, ExportLayout.safeName(null));
        assertEquals("名".repeat(20), ExportLayout.safeName("名".repeat(30)));
        // Windows 不允许目录名以点结尾
        assertFalse(ExportLayout.safeName("西湖.").endsWith("."));
    }

    @Test
    @DisplayName("缩略图：有 thumb_key 就一起打包并在清单里指路，没有就不写 thumb 字段")
    void thumbnailsArePackedWhenAvailable() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                withThumb(photo(11, 1, "originals/2026/11/a.jpg"), "thumbs/2026/11/a.webp")));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/a.jpg"), any())).thenReturn(streamOf(new byte[]{1}));
        when(mediaPhotoClient.streamOriginal(eq("thumbs/2026/11/a.webp"), any())).thenReturn(streamOf(new byte[]{2, 2}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);

        Map<String, byte[]> entries = unzip(out.toByteArray());
        String folder = "photos/2026/2026-10/2026-10-03_01_西湖/";
        String thumbs = "thumbs/2026/2026-10/2026-10-03_01_西湖/";
        assertTrue(entries.containsKey(thumbs + "2026-10-03_1257-001.webp"), "缩略图与 photos 同构");
        JsonNode photoNode = MAPPER.readTree(entries.get(MANIFEST)).get("places").get(0).get("photos").get(0);
        assertEquals(thumbs + "2026-10-03_1257-001.webp", photoNode.get("thumb").asText());
        assertEquals(folder + "2026-10-03_1257-001.jpg", photoNode.get("file").asText());
    }

    @Test
    @DisplayName("缩略图取不到：不影响原图与整包，只是这一张没有 thumb")
    void missingThumbnailDoesNotBreakArchive() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                withThumb(photo(11, 1, "originals/2026/11/a.jpg"), "thumbs/2026/11/gone.webp")));
        when(mediaPhotoClient.streamOriginal(eq("originals/2026/11/a.jpg"), any())).thenReturn(streamOf(new byte[]{1}));
        when(mediaPhotoClient.streamOriginal(eq("thumbs/2026/11/gone.webp"), any()))
                .thenThrow(new RuntimeException("404"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExportService.Stats stats = newService().writeArchive(out);

        assertEquals(1, stats.photos(), "缩略图失败不能把原图算成丢件");
        assertEquals(0, stats.missingPhotos());
        JsonNode photoNode = MAPPER.readTree(unzip(out.toByteArray()).get(MANIFEST))
                .get("places").get(0).get("photos").get(0);
        assertTrue(photoNode.get("thumb").isNull());
        assertTrue(photoNode.get("complete").asBoolean(), "原图是完整的，只是没有缩略图");
    }

    @Test
    @DisplayName("画廊与说明书自解释：数据内嵌、不 fetch，且地点名里的 </script> 不会打断页面")
    void galleryAndReadmeAreSelfContained() throws IOException {
        Place tricky = place(1, "西湖", LocalDate.of(2026, 10, 3));
        tricky.setNote("顺手拍到的 </script> 结尾");
        when(placeMapper.selectList(any())).thenReturn(List.of(tricky));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(photo(11, 1, "originals/a.jpg")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{1}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);
        Map<String, byte[]> entries = unzip(out.toByteArray());

        String gallery = text(entries, "index.html");
        assertTrue(gallery.contains("\"西湖\""), "地点名必须在页面数据里");
        assertTrue(gallery.contains("<\\/script>"), "内嵌 JSON 里的 </script> 必须被转义");
        assertFalse(gallery.contains("fetch("), "file:// 下 fetch 会被拦，画廊不能依赖它");
        assertTrue(gallery.contains("photos/2026/2026-10/2026-10-03_01_西湖/2026-10-03_1257-001.jpg"));

        String readme = text(entries, "README.md");
        assertTrue(readme.contains("1 条记录"), "说明书里的数字必须是这次导出的真实值");
        assertFalse(readme.contains("清水寺"), "模板里的示例目录名不能漏进真包");
        assertFalse(readme.contains("{{"), "占位符必须全部替换掉");
    }

    @Test
    @DisplayName("照片表格：UTF-8 BOM、行数对得上、csv_row 与清单同源、含逗号的地名加引号")
    void photosCsvMatchesManifest() throws IOException {
        Place tricky = place(1, "西湖,断桥", LocalDate.of(2026, 10, 3));
        when(placeMapper.selectList(any())).thenReturn(List.of(tricky));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                photo(11, 1, "originals/a.jpg"), photo(12, 1, "originals/b.jpg")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{1}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);
        Map<String, byte[]> entries = unzip(out.toByteArray());

        String csv = text(entries, "data/photos.csv");
        assertTrue(csv.startsWith("\uFEFF"), "没有 BOM，Excel 在中文 Windows 上会按 GBK 解出乱码");
        String[] lines = csv.substring(1).split("\n");
        assertEquals(3, lines.length, "表头 + 两张照片");
        assertTrue(lines[0].startsWith("file,thumb,place_id,place_name"), "列名要能一眼看懂");
        assertTrue(lines[1].contains("\"西湖,断桥\""), "含逗号的地名必须整体加引号，否则整行错列");

        JsonNode manifest = MAPPER.readTree(entries.get(MANIFEST));
        JsonNode photos = manifest.get("places").get(0).get("photos");
        for (int i = 0; i < photos.size(); i++) {
            assertEquals(i + 2, photos.get(i).get("csvRow").asInt(), "表头占第 1 行");
            assertTrue(lines[i + 1].contains(photos.get(i).get("file").asText()),
                    "CSV 第一列就是包内路径，行号与清单不能再各算一遍");
        }
    }

    @Test
    @DisplayName("每个地点文件夹都有自己的 _place.json：拷走一个目录也能自解释")
    void placeFolderCarriesItsOwnInfo() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(photo(11, 1, "originals/a.jpg")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{1}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);
        Map<String, byte[]> entries = unzip(out.toByteArray());

        String folder = "photos/2026/2026-10/2026-10-03_01_西湖/";
        JsonNode info = MAPPER.readTree(text(entries, folder + "_place.json"));
        assertEquals("西湖", info.get("name").asText());
        assertEquals("2026-10-03", info.get("visitedOn").asText());
        assertEquals(folder.replaceAll("/$", ""), info.get("folder").asText());
        assertEquals(1, info.get("photos").size());
        assertEquals(folder + "2026-10-03_1257-001.jpg", info.get("photos").get(0).get("file").asText());
    }

    @Test
    @DisplayName("预演：按 年-月-城市 分组、顺序即目录顺序、缺日期排最后，未挂地点的照片会提醒")
    void previewGroupsByMonthAndCity() {
        Place kyoto = place(1, "清水寺", LocalDate.of(2026, 10, 3));
        kyoto.setCity("京都市");
        Place fushimi = place(2, "伏见稻荷", LocalDate.of(2026, 10, 3));
        fushimi.setCity("京都市");
        Place hangzhou = place(3, "西湖", LocalDate.of(2026, 10, 20));
        hangzhou.setCity("杭州市");
        Place undated = place(4, "玉龙雪山", null);
        undated.setCity("丽江市");

        when(placeMapper.selectList(any())).thenReturn(List.of(kyoto, fushimi, hangzhou, undated));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                photo(11, 1, "originals/a.jpg"),
                photo(12, 1, "originals/b.jpg"),
                photo(31, 3, "originals/c.jpg"),
                new MediaExportPhoto(99L, null, "originals/orphan.jpg", null, 1, 1, 1L, null, null)));

        ExportPreviewVO preview = newService().preview(new ExportService.Filters(null, null, null, null, null, null, null));

        assertEquals(4, preview.counts().places());
        assertEquals(3, preview.counts().photos());
        assertEquals(1, preview.counts().unassignedPhotos(), "没挂地点的照片不静默消失，要数出来");
        assertEquals(3, preview.groups().size());

        ExportPreviewVO.GroupVO kyotoGroup = preview.groups().get(0);
        assertEquals(2026, kyotoGroup.year());
        assertEquals(10, kyotoGroup.month());
        assertEquals("京都市", kyotoGroup.city());
        assertEquals(2, kyotoGroup.places());
        assertEquals(2, kyotoGroup.photos());
        assertEquals("photos/2026/2026-10/2026-10-03_01_清水寺", kyotoGroup.items().get(0).folder());
        assertEquals("photos/2026/2026-10/2026-10-03_02_伏见稻荷", kyotoGroup.items().get(1).folder(),
                "同日两站按 01/02 定序，预演与真包用同一套规则");

        ExportPreviewVO.GroupVO undatedGroup = preview.groups().get(2);
        assertNull(undatedGroup.year(), "缺日期的分组没有年月，不能编一个");
        assertEquals("玉龙雪山", undatedGroup.items().get(0).name());

        // 体积：原图是精确求和，缩略图按经验值估
        assertEquals(3 * 993_868L, preview.sizes().originals());
        assertEquals(3 * 45_000L, preview.sizes().thumbs());
        assertEquals(preview.sizes().originals() + preview.sizes().thumbs(), preview.sizes().estimated());
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("还没挂到地点")));
    }

    @Test
    @DisplayName("基线：data/export-state.json 记下这次导出了哪些地点与照片")
    void exportStateRecordsTheBaseline() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(
                photo(11, 1, "originals/a.jpg"), photo(12, 1, "originals/b.jpg")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{1}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);

        JsonNode state = MAPPER.readTree(text(unzip(out.toByteArray()), "data/export-state.json"));
        assertEquals(1, state.get("version").asInt());
        assertEquals(1, state.get("counts").get("places").asInt());
        assertEquals(2, state.get("counts").get("photos").asInt());
        assertEquals(1, state.get("placeIds").get(0).asLong());
        assertEquals(11, state.get("photoIds").get(0).asLong());
        assertEquals(12, state.get("photoIds").get(1).asLong());
    }

    /**
     * 带筛选导出：参数与时间轴页面一一对应，必须过滤出同一批记录。
     *
     * <p>特意混了"月份跨年""有照片要靠 media 张数""未评分"这几种容易与页面算出不同结果的组合：
     * 页面写"当前 1 条"，包里就必须是 1 条，多一条少一条都是数据事故。</p>
     */
    @Test
    @DisplayName("带筛选导出：时间/地点/关键词/内容与页面同口径；回执张数只算选中的地点")
    void exportWithFilters() {
        Place west = place(1, "西湖", LocalDate.of(2026, 10, 3));
        Place lingyin = place(2, "灵隐寺", LocalDate.of(2026, 11, 16));
        lingyin.setNote(null);
        lingyin.setRating(4);
        Place tianyige = place(3, "天一阁", LocalDate.of(2025, 10, 1));
        tianyige.setCity("宁波市");
        tianyige.setNote(null);
        tianyige.setRating(null);

        when(placeMapper.selectList(any())).thenReturn(List.of(west, lingyin, tianyige));
        when(mediaPhotoClient.allForExport()).thenReturn(List.of(photo(11, 1, "originals/2026/10/a.jpg")));

        ExportService service = newService();

        assertEquals(List.of(1L, 3L), ids(service.prepare(new ExportService.Filters(null, 10, null, null, null, null, null))));
        assertEquals(List.of(1L), ids(service.prepare(new ExportService.Filters(2026, 10, null, null, null, null, null))));
        assertEquals(List.of(3L), ids(service.prepare(new ExportService.Filters(null, null, null, null, null, "none", null))));
        assertEquals(List.of(1L), ids(service.prepare(new ExportService.Filters(null, null, null, null, "断桥", null, null))));
        assertEquals(List.of(1L), ids(service.prepare(new ExportService.Filters(null, null, null, null, null, null, "photo"))));
        assertEquals(List.of(1L), ids(service.prepare(new ExportService.Filters(null, null, null, null, null, null, "note"))));
        assertEquals(List.of(1L), ids(service.prepare(new ExportService.Filters(null, null, null, null, null, null, "note,photo"))));
        assertEquals(List.of(1L, 2L), ids(service.prepare(new ExportService.Filters(null, null, "浙江省", "杭州市", null, null, null))));
        // 三天的日期各不相同 → "同一天多条"应为空
        assertTrue(service.prepare(new ExportService.Filters(null, null, null, null, null, null, "multi")).places().isEmpty());
        // 无参数 = 全量，老行为不变
        assertEquals(3, service.prepare().places().size());

        // 回执张数只算选中的地点：全量 1 张；筛到"只有灵隐寺"就该是 0 张
        assertEquals(1, service.prepare().photoCount());
        assertEquals(0, service.prepare(new ExportService.Filters(2026, 11, null, null, null, null, null)).photoCount());
        assertTrue(service.prepare().originalBytes() > 0);
    }

    private static List<Long> ids(ExportService.Plan plan) {
        return plan.places().stream().map(Place::getId).toList();
    }
}

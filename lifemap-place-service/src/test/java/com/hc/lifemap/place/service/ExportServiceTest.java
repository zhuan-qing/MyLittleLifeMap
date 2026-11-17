package com.hc.lifemap.place.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.hc.lifemap.place.client.MediaExportPhoto;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceMapper;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * P6-T02 的包结构测试：导出件里到底有什么、少一张照片时怎么记。
 *
 * <p>这一层验的是"解压后能不能自洽"，不是"zip 能不能生成"：</p>
 * <ol>
 *   <li>清单最后写，所以它的 {@code photos[].file} 必须与包里真实条目逐一对应；</li>
 *   <li>单张取不到 → 跳过、{@code missingPhotos} 计数 +1，其余照片照常打包；</li>
 *   <li>照片清单整体拿不到 → 整包失败（不能产出一个"地点都在、照片全无"的假备份）。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class ExportServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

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

    private static MediaExportPhoto photo(long id, long placeId, String key) {
        return new MediaExportPhoto(id, placeId, key, 1280, 800, 993_868L,
                OffsetDateTime.parse("2026-11-16T12:57:00+08:00"));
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
    @DisplayName("正常导出：原图按 地点id/日期_序号 落进 originals/，清单逐条对应")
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
        assertTrue(entries.containsKey("place.json"), "清单必须在包里");
        assertEquals(3, entries.get("originals/p1/2026-10-03_01.png").length);
        assertEquals(2, entries.get("originals/p1/2026-10-03_02.jpg").length);
        assertEquals(1, entries.get("originals/p2/2026-11-16_01.webp").length);
        assertEquals("place.json", new ArrayList<>(entries.keySet()).get(entries.size() - 1),
                "清单最后写，所以它反映的是包里真实存在的文件");
    }

    @Test
    @DisplayName("清单内容：中文原名、两套坐标、日期与照片文件路径都在，时间是 ISO 字符串")
    void manifestIsReadable() throws IOException {
        when(placeMapper.selectList(any())).thenReturn(List.of(place(1, "西湖", LocalDate.of(2026, 10, 3))));
        when(mediaPhotoClient.allForExport())
                .thenReturn(List.of(photo(11, 1, "originals/2026/11/aaa.png")));
        when(mediaPhotoClient.streamOriginal(any(), any())).thenReturn(streamOf(new byte[]{9}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        newService().writeArchive(out);

        JsonNode manifest = MAPPER.readTree(unzip(out.toByteArray()).get("place.json"));
        assertEquals(1, manifest.get("version").asInt());
        assertEquals(1, manifest.get("counts").get("places").asInt());
        assertEquals(1, manifest.get("counts").get("photos").asInt());
        assertEquals(0, manifest.get("counts").get("missingPhotos").asInt());

        JsonNode west = manifest.get("places").get(0);
        assertEquals("西湖", west.get("name").asText());
        assertEquals("330106", west.get("adcode").asText());
        assertEquals("2026-10-03", west.get("visitedOn").asText());
        assertEquals(120.144148, west.get("lngWgs").asDouble(), 1e-9);
        assertEquals("2026-11-16T20:00:00+08:00", west.get("createdAt").asText(),
                "时间戳必须是带偏移的字符串，不能是 epoch 数字");

        JsonNode firstPhoto = west.get("photos").get(0);
        assertEquals("originals/p1/2026-10-03_01.png", firstPhoto.get("file").asText());
        assertEquals(1280, firstPhoto.get("width").asInt());
        assertEquals(993_868L, firstPhoto.get("bytes").asLong());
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
        assertTrue(entries.containsKey("originals/p1/2026-10-03_01.png"));
        assertTrue(!entries.containsKey("originals/p1/2026-10-03_02.png"), "取不到的那张不进包");

        JsonNode manifest = MAPPER.readTree(entries.get("place.json"));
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
        assertTrue(entries.containsKey("originals/p1/2026-10-03_01.png"), "条目已经开了，zip 里就会留下它");
        JsonNode manifest = MAPPER.readTree(entries.get("place.json"));
        JsonNode photoNode = manifest.get("places").get(0).get("photos").get(0);
        assertTrue(!photoNode.get("complete").asBoolean(), "截断的那张必须标成不完整");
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
        JsonNode manifest = MAPPER.readTree(unzip(out.toByteArray()).get("place.json"));
        assertTrue(manifest.get("places").get(0).get("photos").isArray());
        assertEquals(0, manifest.get("places").get(0).get("photos").size());
    }

    @Test
    @DisplayName("文件名全 ASCII：地点名不进路径，扩展名按原图 key 走")
    void entryNameIsAsciiAndKeepsExtension() {
        ExportService service = newService();
        Place p = place(12, "西湖", LocalDate.of(2026, 10, 3));

        assertEquals("originals/p12/2026-10-03_01.png",
                service.originalEntryName(p, photo(1, 12, "originals/2026/11/uuid.png"), 1));
        assertEquals("originals/p12/2026-10-03_07.jpg",
                service.originalEntryName(p, photo(7, 12, "originals/2026/11/uuid.jpg"), 7));
        // 没有扩展名 / 扩展名不像扩展名时留空，宁可不带后缀也不要拼出半个文件名
        assertEquals("originals/p12/2026-10-03_01",
                service.originalEntryName(p, photo(1, 12, "originals/2026/11/noext"), 1));
        assertEquals("originals/p12/2026-10-03_01",
                service.originalEntryName(p, photo(1, 12, "originals/2026/11/x.verylongext"), 1));
        // 日期缺失时用占位，不能让整条记录因为一个 null 掉出清单
        assertEquals("originals/p12/unknown-date_01.png",
                service.originalEntryName(place(12, "西湖", null), photo(1, 12, "originals/x.png"), 1));
    }

    /**
     * 带筛选导出（T-导出）：参数与时间轴页面一一对应，必须过滤出同一批记录。
     *
     * <p>特意混了"月份跨年""有照片要靠 media 张数""未评分"这几种容易与页面算出不同结果的组合：
     * 页面写"当前 1 条"，包里就必须是 1 条，多一条少一条都是数据事故。</p>
     */
    @Test
    @DisplayName("带筛选导出：时间/地点/关键词/内容与页面同口径")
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
    }

    private static List<Long> ids(ExportService.Plan plan) {
        return plan.places().stream().map(Place::getId).toList();
    }
}

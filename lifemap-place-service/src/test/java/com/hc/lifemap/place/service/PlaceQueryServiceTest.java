package com.hc.lifemap.place.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.client.MediaPhotoClient;
import com.hc.lifemap.place.client.MediaPhotoVO;
import com.hc.lifemap.place.dto.PageResult;
import com.hc.lifemap.place.dto.PlaceListItemVO;
import com.hc.lifemap.place.dto.PlacePhotoVO;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceMapper;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B1 的口径测试：列表的照片张数与封面怎么来、拿不到时降级成什么。
 *
 * <p>这一层最容易被写错的两个点，正好都在这里断言：</p>
 * <ol>
 *   <li><b>0 与 null 不是一回事。</b>0 = 问过了，确实没照片；null = 没问到。
 *       写反了以后前端会把"media 挂了"显示成"这条记录没有照片"。</li>
 *   <li><b>跨服务失败不能把列表带崩。</b>照片是次要信息，media 抖一下就让时间轴整页
 *       500 是不可接受的。</li>
 * </ol>
 *
 * <p>用 Mockito 不起 Spring 上下文：这里验的是编排逻辑，Feign 的序列化由
 * {@code MediaPhotoClientTest} 那种「真发一次请求」的测试负责（另见 dev_doc 的手工 curl）。</p>
 */
@ExtendWith(MockitoExtension.class)
class PlaceQueryServiceTest {

    @Mock
    private PlaceMapper placeMapper;

    @Mock
    private MediaPhotoClient mediaPhotoClient;

    private PlaceQueryService newService() {
        return new PlaceQueryService(placeMapper, mediaPhotoClient);
    }

    private static Place place(long id, String name) {
        Place p = new Place();
        p.setId(id);
        p.setName(name);
        p.setLng(new BigDecimal("120.148871"));
        p.setLat(new BigDecimal("30.247482"));
        p.setAdcode("330106");
        p.setProvince("浙江省");
        p.setCity("杭州市");
        p.setVisitedOn(LocalDate.of(2024, 4, 6));
        p.setRating(4);
        p.setNote("湖边走了很久");
        return p;
    }

    private static MediaPhotoVO photo(long id, String thumbUrl) {
        return new MediaPhotoVO(id, thumbUrl, "https://s3/mid/" + id + ".webp",
                "https://s3/webp/" + id + ".webp", 2048, 1536);
    }

    private static Page<Place> pageOf(Place... places) {
        Page<Place> page = new Page<>(1, 20);
        page.setRecords(List.of(places));
        page.setTotal(places.length);
        return page;
    }

    private void stubPage(Page<Place> page) {
        when(placeMapper.selectPage(ArgumentMatchers.<Page<Place>>any(), any())).thenReturn(page);
    }

    @Test
    @DisplayName("有照片：张数取列表长度，封面取 id 最小的那张")
    void listFillsPhotoCountAndCover() {
        stubPage(pageOf(place(1, "西湖"), place(2, "灵隐寺")));
        when(mediaPhotoClient.byPlaceIds(any())).thenReturn(Map.of(
                1L, List.of(photo(101, "u-101"), photo(102, "u-102")),
                2L, List.of(photo(201, "u-201"))));

        PageResult<PlaceListItemVO> result = newService().list(1, 20, null);

        PlaceListItemVO west = result.list().get(0);
        assertEquals(2, west.photoCount());
        assertEquals("u-101", west.thumbUrl());

        PlaceListItemVO lingyin = result.list().get(1);
        assertEquals(1, lingyin.photoCount());
        assertEquals("u-201", lingyin.thumbUrl());
    }

    @Test
    @DisplayName("media 没返回某个地点 = 这条确实没有照片，张数是 0 而不是 null")
    void absentPlaceMeansZeroPhotos() {
        stubPage(pageOf(place(1, "西湖"), place(2, "灵隐寺")));
        when(mediaPhotoClient.byPlaceIds(any())).thenReturn(Map.of(1L, List.of(photo(101, "u-101"))));

        PageResult<PlaceListItemVO> result = newService().list(1, 20, null);

        assertEquals(1, result.list().get(0).photoCount());
        assertEquals(0, result.list().get(1).photoCount());
        assertNull(result.list().get(1).thumbUrl(), "没有封面时应该是 null，前端用色块占位");
    }

    @Test
    @DisplayName("media 抛异常：列表照常返回，photoCount 降级为 null（不是 0）")
    void mediaFailureDegradesToNull() {
        stubPage(pageOf(place(1, "西湖")));
        when(mediaPhotoClient.byPlaceIds(any())).thenThrow(new RuntimeException("connection refused"));

        PageResult<PlaceListItemVO> result = newService().list(1, 20, null);

        assertEquals(1, result.list().size(), "照片拿不到不影响列表本身");
        assertNull(result.list().get(0).photoCount(), "没问到就是 null，不能替用户断言没有照片");
        assertNull(result.list().get(0).thumbUrl());
    }

    @Test
    @DisplayName("Feign 的真实异常类型同样被兜住（不是只 catch RuntimeException 的字面意思）")
    void feignExceptionAlsoDegrades() {
        stubPage(pageOf(place(1, "西湖")));
        Request request = Request.create(Request.HttpMethod.GET, "http://media-service/internal/photos",
                Map.of(), null, StandardCharsets.UTF_8, null);
        when(mediaPhotoClient.byPlaceIds(any()))
                .thenThrow(new FeignException.ServiceUnavailable("503", request, null, Map.of()));

        PageResult<PlaceListItemVO> result = newService().list(1, 20, null);

        assertNull(result.list().get(0).photoCount());
        assertEquals("西湖", result.list().get(0).name(), "其余字段不受影响");
    }

    @Test
    @DisplayName("media 返回 null（协议异常）：全部按 0 张处理，不 NPE")
    void nullResponseTreatedAsNoPhotos() {
        stubPage(pageOf(place(1, "西湖")));
        when(mediaPhotoClient.byPlaceIds(any())).thenReturn(null);

        PageResult<PlaceListItemVO> result = newService().list(1, 20, null);

        assertEquals(0, result.list().get(0).photoCount());
    }

    @Test
    @DisplayName("空页不发跨服务请求：省一次必然返回空 map 的往返")
    void emptyPageSkipsMediaCall() {
        stubPage(pageOf());

        newService().list(1, 20, null);

        verify(mediaPhotoClient, never()).byPlaceIds(any());
    }

    @Test
    @DisplayName("一次请求覆盖整页：逐个地点循环调 media 就是 N+1")
    void oneCallForWholePage() {
        stubPage(pageOf(place(1, "A"), place(2, "B"), place(3, "C")));
        when(mediaPhotoClient.byPlaceIds(any())).thenReturn(Map.of());

        newService().list(1, 20, null);

        ArgumentCaptor<java.util.Collection<Long>> captor = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(mediaPhotoClient).byPlaceIds(captor.capture());
        assertEquals(List.of(1L, 2L, 3L), List.copyOf(captor.getValue()));
    }

    @Test
    @DisplayName("page<1 抛 10400，且不查库也不问 media")
    void invalidPageRejectedBeforeAnyQuery() {
        BizException ex = assertThrows(BizException.class, () -> newService().list(0, 20, null));

        assertEquals(ErrorCode.BAD_REQUEST, ex.errorCode());
        verify(placeMapper, never()).selectPage(ArgumentMatchers.<Page<Place>>any(), any());
        verify(mediaPhotoClient, never()).byPlaceIds(any());
    }

    @Test
    @DisplayName("详情不受影响：仍然是 14 个字段，不带照片")
    void detailUnchanged() {
        Place p = place(1, "西湖");
        when(placeMapper.selectById(1L)).thenReturn(p);

        assertNotNull(newService().detail(1L).name());
        verify(mediaPhotoClient, never()).byPlaceIds(any());
    }

    /* ---------- B2：详情页照片列表 ---------- */

    @Test
    @DisplayName("照片列表：按 media 给的顺序透传，字段一一对应")
    void photosPassthrough() {
        when(placeMapper.selectById(1L)).thenReturn(place(1, "西湖"));
        when(mediaPhotoClient.byPlaceIds(List.of(1L))).thenReturn(Map.of(
                1L, List.of(photo(101, "u-101"), photo(102, "u-102"), photo(103, "u-103"))));

        List<PlacePhotoVO> photos = newService().photos(1L);

        assertEquals(3, photos.size());
        assertEquals(101L, photos.get(0).id());
        assertEquals("u-101", photos.get(0).thumbUrl());
        assertEquals("https://s3/webp/101.webp", photos.get(0).webpUrl());
        assertEquals(2048, photos.get(0).width());
        assertEquals(1536, photos.get(0).height());
    }

    @Test
    @DisplayName("media 没有这条的照片：空列表（不是 null，前端少一个判空分支）")
    void photosEmptyWhenNone() {
        when(placeMapper.selectById(1L)).thenReturn(place(1, "西湖"));
        when(mediaPhotoClient.byPlaceIds(List.of(1L))).thenReturn(Map.of());

        assertTrue(newService().photos(1L).isEmpty());
    }

    @Test
    @DisplayName("media 返回 null（协议异常）：空列表，不 NPE")
    void photosNullResponse() {
        when(placeMapper.selectById(1L)).thenReturn(place(1, "西湖"));
        when(mediaPhotoClient.byPlaceIds(List.of(1L))).thenReturn(null);

        assertTrue(newService().photos(1L).isEmpty());
    }

    @Test
    @DisplayName("地点不存在：10404，且不去问 media")
    void photosOfMissingPlaceIs404() {
        when(placeMapper.selectById(9L)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> newService().photos(9L));

        assertEquals(ErrorCode.NOT_FOUND, ex.errorCode());
        verify(mediaPhotoClient, never()).byPlaceIds(any());
    }

    @Test
    @DisplayName("软删的地点同样 10404：不能给已删除的记录供图")
    void photosOfDeletedPlaceIs404() {
        Place deleted = place(1, "西湖");
        deleted.setDeletedAt(java.time.OffsetDateTime.now());
        when(placeMapper.selectById(1L)).thenReturn(deleted);

        BizException ex = assertThrows(BizException.class, () -> newService().photos(1L));

        assertEquals(ErrorCode.NOT_FOUND, ex.errorCode());
        verify(mediaPhotoClient, never()).byPlaceIds(any());
    }

    @Test
    @DisplayName("media 挂了：抛 50000 而不是返回空列表——空列表的含义是'确实没有照片'")
    void photosFailLoudlyWhenMediaDown() {
        when(placeMapper.selectById(1L)).thenReturn(place(1, "西湖"));
        when(mediaPhotoClient.byPlaceIds(any())).thenThrow(new RuntimeException("connection refused"));

        BizException ex = assertThrows(BizException.class, () -> newService().photos(1L));

        assertEquals(ErrorCode.INTERNAL_ERROR, ex.errorCode());
        assertTrue(ex.getMessage().contains("照片服务"));
    }
}

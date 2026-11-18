package com.hc.lifemap.place.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hc.lifemap.common.api.ErrorCode;
import com.hc.lifemap.place.constant.PlaceEventType;
import com.hc.lifemap.place.dto.PlaceCreateRequest;
import com.hc.lifemap.place.dto.PlaceUpdateRequest;
import com.hc.lifemap.place.dto.PlaceVO;
import com.hc.lifemap.place.entity.Place;
import com.hc.lifemap.place.entity.PlaceEvent;
import com.hc.lifemap.place.exception.BizException;
import com.hc.lifemap.place.mapper.PlaceEventMapper;
import com.hc.lifemap.place.mapper.PlaceMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 写入侧的口径测试：坐标以哪套为真值、局部更新只改传了的字段、目标不存在时的错误码。
 *
 * <p>用 Mockito 而不起 Spring 上下文：这里验的是纯逻辑，真库的列映射已由
 * {@code PlaceMapperTest} 覆盖。局部更新断言的是 update wrapper 的 SET 子句——
 * 这正是"没传的字段会被写成 null"那类 bug 的唯一暴露点。</p>
 */
@ExtendWith(MockitoExtension.class)
class PlaceServiceTest {

    private static final long GENERATED_ID = 7L;

    /** 杭州西湖，GCJ-02。 */
    private static final double GCJ_LNG = 120.148871;
    private static final double GCJ_LAT = 30.247482;

    @Mock
    private PlaceMapper placeMapper;

    @Mock
    private PlaceEventMapper placeEventMapper;

    private final AtomicReference<Place> inserted = new AtomicReference<>();

    private PlaceCommandService placeCommandService;

    @BeforeEach
    void setUp() {
        placeCommandService = new PlaceCommandService(placeMapper, placeEventMapper);
    }

    /**
     * 纯 Mockito 测试里没有 MyBatis 启动流程，{@code LambdaUpdateWrapper} 解析
     * {@code Place::getRating} 这类方法引用时找不到 TableInfo 会抛
     * {@code can not find lambda cache for this entity}。手动注册一次即可——
     * 生产环境由 mapper 扫描完成这步。
     */
    @BeforeAll
    static void registerTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.hc.lifemap.place.mapper.PlaceMapper");
        TableInfoHelper.initTableInfo(assistant, Place.class);
    }

    @Test
    @DisplayName("只给 GCJ 坐标时，自动反解出 WGS 并一起落库")
    void gcjOnlyInputFillsWgsColumns() {
        stubSuccessfulInsert();

        PlaceVO vo = placeCommandService.create(newCreateRequest(new BigDecimal("120.148871"),
                new BigDecimal("30.247482"), null, null));

        Place saved = inserted.get();
        assertNotNull(saved, "insert 没有被调用");
        assertEquals(0, new BigDecimal("120.148871").compareTo(saved.getLng()), "GCJ 经度不该被改动");
        assertEquals(0, new BigDecimal("30.247482").compareTo(saved.getLat()), "GCJ 纬度不该被改动");
        assertNotNull(saved.getLngWgs(), "lng_wgs 不能为 null");
        assertNotNull(saved.getLatWgs(), "lat_wgs 不能为 null");

        double lngShift = saved.getLng().doubleValue() - saved.getLngWgs().doubleValue();
        assertTrue(lngShift > 0.002 && lngShift < 0.006, "经度偏移量应在 0.002–0.006 度，实际 " + lngShift);
        // 杭州一带纬度方向相反：WGS 纬度比 GCJ 纬度大。这条专防"两套抄成一套"
        assertTrue(saved.getLatWgs().compareTo(saved.getLat()) > 0, "此处 WGS 纬度应大于 GCJ 纬度");

        assertEquals(saved.getLngWgs(), vo.lngWgs());
    }

    @Test
    @DisplayName("给了 WGS 坐标时以它为真值正算 GCJ，忽略请求里的 lng/lat")
    void wgsInputOverridesGcj() {
        stubSuccessfulInsert();

        placeCommandService.create(newCreateRequest(BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("120.144521"), new BigDecimal("30.245103")));

        Place saved = inserted.get();
        assertEquals(0, new BigDecimal("120.144521").compareTo(saved.getLngWgs()), "WGS 经度不该被改动");
        assertEquals(0, new BigDecimal("30.245103").compareTo(saved.getLatWgs()), "WGS 纬度不该被改动");
        // 偏移方向随地区变号：北京、乌鲁木齐为正，上海、杭州为负
        assertEquals(120.1492, saved.getLng().doubleValue(), 5e-4, "GCJ 经度应由正算得到");
        assertEquals(30.2428, saved.getLat().doubleValue(), 5e-4, "GCJ 纬度应由正算得到");
    }

    @Test
    @DisplayName("WGS 只给一半时报 10400，不猜另一半")
    void halfPairWgsIsRejected() {
        BizException ex = assertThrows(BizException.class,
                () -> placeCommandService.create(newCreateRequest(new BigDecimal("120.148871"),
                        new BigDecimal("30.247482"), new BigDecimal("120.144521"), null)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.errorCode());
    }

    @Test
    @DisplayName("只给 WGS 坐标（照片导入的形态）时，由它正算 GCJ")
    void wgsOnlyInputIsAccepted() {
        stubSuccessfulInsert();

        // lng/lat 为 null：DTO 上那两个 @NotNull 已放开，这条专守"只带 EXIF 坐标"的入参
        placeCommandService.create(newCreateRequest(null, null,
                new BigDecimal("120.144521"), new BigDecimal("30.245103")));

        Place saved = inserted.get();
        assertNotNull(saved, "insert 没有被调用");
        assertEquals(0, new BigDecimal("120.144521").compareTo(saved.getLngWgs()), "WGS 经度原样保存");
        assertEquals(0, new BigDecimal("30.245103").compareTo(saved.getLatWgs()), "WGS 纬度原样保存");
        assertEquals(120.1492, saved.getLng().doubleValue(), 5e-4, "GCJ 经度应由 WGS 正算得到");
        assertEquals(30.2428, saved.getLat().doubleValue(), 5e-4, "GCJ 纬度应由 WGS 正算得到");
    }

    @Test
    @DisplayName("两套坐标都不给时报 10400，不落一条无坐标的记录")
    void missingBothCoordinatesIsRejected() {
        BizException ex = assertThrows(BizException.class,
                () -> placeCommandService.create(newCreateRequest(null, null, null, null)));

        assertEquals(ErrorCode.BAD_REQUEST, ex.errorCode());
    }

    @Test
    @DisplayName("局部更新只写传了的字段，并显式刷新 updatedAt")
    @SuppressWarnings("unchecked")
    void updateOnlyTouchesProvidedFields() {
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(existingPlace());

        placeCommandService.update(GENERATED_ID, new PlaceUpdateRequest(
                null, null, null, null, null, null, null, null, null, 4, "改了笔记"));

        ArgumentCaptor<Wrapper<Place>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(placeMapper).update(isNull(), captor.capture());
        String sqlSet = ((LambdaUpdateWrapper<Place>) captor.getValue()).getSqlSet();

        assertTrue(sqlSet.contains("rating="), "rating 应被写入：" + sqlSet);
        assertTrue(sqlSet.contains("note="), "note 应被写入：" + sqlSet);
        assertTrue(sqlSet.contains("updated_at="), "updated_at 必须显式刷新：" + sqlSet);
        assertFalse(sqlSet.contains("name=") || sqlSet.contains("visited_on="),
                "没传的字段不该出现在 SET 子句：" + sqlSet);
    }

    @Test
    @DisplayName("一个字段都没传时不产生写操作")
    void updateWithoutFieldsDoesNotWrite() {
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(existingPlace());

        PlaceVO vo = placeCommandService.update(GENERATED_ID, new PlaceUpdateRequest(
                null, null, null, null, null, null, null, null, null, null, null));

        verify(placeMapper, never()).update(any(), any());
        assertEquals(existingPlace().getName(), vo.name());
    }

    @Test
    @DisplayName("id 不存在或已软删都返回 10404")
    void updateRejectsMissingOrDeletedPlace() {
        when(placeMapper.selectById(9999L)).thenReturn(null);
        Place deleted = existingPlace();
        deleted.setDeletedAt(OffsetDateTime.now());
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(deleted);

        PlaceUpdateRequest request = new PlaceUpdateRequest(
                null, null, null, null, null, null, null, null, null, 3, null);

        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> placeCommandService.update(9999L, request)).errorCode());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BizException.class, () -> placeCommandService.update(GENERATED_ID, request)).errorCode());
    }

    @Test
    @DisplayName("只给经度或只给纬度时报 10400，不拿旧值凑一个点")
    void updateRejectsUnpairedCoordinate() {
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(existingPlace());

        PlaceUpdateRequest request = new PlaceUpdateRequest(
                null, new BigDecimal("120.148871"), null, null, null, null, null, null, null, null, null);

        BizException ex = assertThrows(BizException.class,
                () -> placeCommandService.update(GENERATED_ID, request));
        assertEquals(ErrorCode.BAD_REQUEST, ex.errorCode());
    }

    /** 软删要同时落地两件事：标记与事件。只写其中一件都会让照片永远没人清理。 */
    @Test
    @DisplayName("软删写入 deleted_at 并留下一条待处理事件")
    @SuppressWarnings("unchecked")
    void deleteMarksRowAndWritesEvent() {
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(existingPlace());
        when(placeMapper.update(isNull(), any())).thenReturn(1);

        placeCommandService.delete(GENERATED_ID);

        ArgumentCaptor<Wrapper<Place>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(placeMapper).update(isNull(), wrapperCaptor.capture());
        String sqlSet = ((LambdaUpdateWrapper<Place>) wrapperCaptor.getValue()).getSqlSet();
        assertTrue(sqlSet.contains("deleted_at="), "deleted_at 应被写入：" + sqlSet);

        ArgumentCaptor<PlaceEvent> eventCaptor = ArgumentCaptor.forClass(PlaceEvent.class);
        verify(placeEventMapper).insert(eventCaptor.capture());
        PlaceEvent event = eventCaptor.getValue();
        assertEquals(GENERATED_ID, event.getPlaceId());
        assertEquals(PlaceEventType.PLACE_DELETED.name(), event.getEventType());
        assertEquals(0, event.getStatus(), "新事件必须是待处理");
    }

    /** 重复删不能再写第二条事件，否则 media 会对同一批照片重复处理。 */
    @Test
    @DisplayName("重复软删不再写库，也不抛错")
    void deleteIsIdempotent() {
        Place deleted = existingPlace();
        deleted.setDeletedAt(OffsetDateTime.now());
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(deleted);

        placeCommandService.delete(GENERATED_ID);

        verify(placeMapper, never()).update(any(), any());
        verify(placeEventMapper, never()).insert(any(PlaceEvent.class));
    }

    /** 删一个不存在的 id 也返回成功：DELETE 的幂等语义不该因为"本来就没有"而变成错误。 */
    @Test
    @DisplayName("删不存在的 id 静默成功")
    void deleteMissingIdIsSilent() {
        when(placeMapper.selectById(9999L)).thenReturn(null);

        placeCommandService.delete(9999L);

        verify(placeMapper, never()).update(any(), any());
        verify(placeEventMapper, never()).insert(any(PlaceEvent.class));
    }

    /** 并发场景：先查后改之间别人已经删掉，update 影响 0 行，就不该再补一条事件。 */
    @Test
    @DisplayName("条件更新未命中时不写事件")
    void deleteSkipsEventWhenRowAlreadyGone() {
        when(placeMapper.selectById(GENERATED_ID)).thenReturn(existingPlace());
        when(placeMapper.update(isNull(), any())).thenReturn(0);

        placeCommandService.delete(GENERATED_ID);

        verify(placeEventMapper, never()).insert(any(PlaceEvent.class));
    }

    /** 让 insert"成功并回填主键"，让 selectById 回查到刚插入的那一行。 */
    private void stubSuccessfulInsert() {
        when(placeMapper.insert(any(Place.class))).thenAnswer(invocation -> {
            Place place = invocation.getArgument(0);
            place.setId(GENERATED_ID);
            inserted.set(place);
            return 1;
        });
        when(placeMapper.selectById(GENERATED_ID)).thenAnswer(invocation -> inserted.get());
    }

    private Place existingPlace() {
        Place place = new Place();
        place.setId(GENERATED_ID);
        place.setName("西湖");
        place.setLng(BigDecimal.valueOf(GCJ_LNG));
        place.setLat(BigDecimal.valueOf(GCJ_LAT));
        place.setVisitedOn(LocalDate.of(2026, 10, 3));
        return place;
    }

    /** 只关心坐标的新增请求，其余字段给最小合法值。 */
    private PlaceCreateRequest newCreateRequest(BigDecimal lng, BigDecimal lat,
                                                BigDecimal lngWgs, BigDecimal latWgs) {
        return new PlaceCreateRequest("西湖", lng, lat, lngWgs, latWgs,
                null, null, null, LocalDate.of(2026, 10, 3), 5, null);
    }
}

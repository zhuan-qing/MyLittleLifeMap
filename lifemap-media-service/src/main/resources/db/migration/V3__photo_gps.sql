-- V3：照片的 EXIF 坐标（V2-B / T14）
--
-- 为什么落在 photo 表：批量导入的分组必须靠坐标，而刷新恢复 / 断点续传的时候
-- 前端手里的 File 已经没了，只能从服务端拿回来。存在这里也顺带让导出不必再读原图。
--
-- 与 V1 的区别：V1 的解析接口是不落库的（用户可能解析完就放弃，照片不该在桶里留孤儿）；
-- 这里照片已经传上来了，坐标是它的固有属性，跟着它走。
--
-- V1 之前入库的老照片这两列为 NULL，属于正常状态：那时还没有批量导入，没人需要它们。

ALTER TABLE photo
    ADD COLUMN IF NOT EXISTS lng_wgs NUMERIC(10, 6);

ALTER TABLE photo
    ADD COLUMN IF NOT EXISTS lat_wgs NUMERIC(10, 6);

COMMENT ON COLUMN photo.lng_wgs IS 'EXIF 里的 WGS-84 经度原值；GCJ-02 的换算由 place-service 负责，媒体服务不碰坐标系';
COMMENT ON COLUMN photo.lat_wgs IS 'EXIF 里的 WGS-84 纬度原值';

-- 不额外建坐标索引：查询永远是"先按 batch_id 取出几十到几百行再过滤"，
-- 走 idx_photo_batch 之后在内存里筛就够，多一个索引只会拖慢写入。

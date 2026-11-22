-- =====================================================================
-- V5：给 taken_at 记一个出处（P0 · 微信图时间错乱）
--
-- 由来：以前 taken_at 只有两种来源——EXIF 的 DateTimeOriginal，或者上传那一刻。
-- 微信转发/保存的图、微信自带相机（wx_camera_*.jpg）的图整段 EXIF 被剥掉，
-- 于是全部被记成"上传时刻"，而且因为 taken_at 永远有值，导入界面的「需补日期」
-- 永远不亮——用户看不出这个日期是猜的。
--
-- 现在回落的每一级都记下来（exif / filename / filetime / upload），前端据此
-- 在导入页标一句"按文件时间推定，可以改"。
--
-- 存量不回填：V5 之前的记录已经无法分辨当初是 EXIF 还是 now()，
-- 猜一个比留 NULL 更糟。NULL 的含义就是"不知道"，前端按"不标注"处理。
-- =====================================================================

ALTER TABLE photo
    ADD COLUMN taken_at_source VARCHAR(16);

COMMENT ON COLUMN photo.taken_at_source IS
    'taken_at 的来源：exif=EXIF DateTimeOriginal，filename=wx_camera_<毫秒>文件名，filetime=客户端文件修改时间，upload=上传时刻（推定）；NULL 表示 V5 之前入库、无从分辨';

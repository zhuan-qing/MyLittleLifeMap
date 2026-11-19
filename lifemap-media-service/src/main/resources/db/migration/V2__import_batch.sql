-- V2：批量导入的暂存能力（V2-B / T13）
--
-- 为什么改 photo 而不是新建 staged_photo 表：
-- 批量导入要"先传上来、断点续传、整批撤销"，照片在确认前必须已经在服务端。新建一张表
-- 等于把原图 / WebP / 缩略图 / 预签名 / 删除 / 对账这六件事复刻一遍，两张表还要永远同步。
-- 改成 place_id 可空 + batch_id，则**所有读路径都不用动**——它们全是 where place_id = ?，
-- 天然看不到暂存照片。
--
-- 约束 ck_photo_owner 保证"照片要么属于一条记录、要么属于一个批次"，不允许两边都空：
-- 两边都空的照片谁也不会去清理，会成为永久孤儿。

ALTER TABLE photo
    ALTER COLUMN place_id DROP NOT NULL;

ALTER TABLE photo
    ADD COLUMN IF NOT EXISTS batch_id BIGINT;

ALTER TABLE photo
    ADD COLUMN IF NOT EXISTS batch_seq INT;

-- 幂等写法：本地库可能已手工加过这条约束，直接 ADD 会失败
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_photo_owner') THEN
        ALTER TABLE photo
            ADD CONSTRAINT ck_photo_owner CHECK (place_id IS NOT NULL OR batch_id IS NOT NULL);
    END IF;
END $$;

-- 部分索引：只覆盖暂存中的照片（确认后就绑上 place_id，不再需要它）。
-- 按 place_id 查的既有路径仍走 idx_photo_place，这条不会拖慢它们。
CREATE INDEX IF NOT EXISTS idx_photo_batch ON photo (batch_id) WHERE batch_id IS NOT NULL;

COMMENT ON COLUMN photo.place_id IS '所属地点 ID；暂存期间为空，确认后回填。跨库引用，不建外键';
COMMENT ON COLUMN photo.batch_id IS '所属导入批次；确认后置空。place_id 与它至少有一个非空';
COMMENT ON COLUMN photo.batch_seq IS '批内顺序，撤销或恢复时按它还原原始排列';

-- 批次本身：只管状态与有效期，照片细节在 photo 表
CREATE TABLE IF NOT EXISTS import_batch
(
    id           BIGSERIAL PRIMARY KEY,
    -- 0 待确认 / 1 已确认 / 2 已撤销
    status       SMALLINT    NOT NULL DEFAULT 0,
    -- 前端申领的容量，用于"第 n / m 张"的进度；实际张数以 photo 表 count 为准
    total        INT         NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    confirmed_at TIMESTAMPTZ,
    -- 过期时间到点由 PhotoReconcileJob 清理（T15）：用户传完就忘，不能一直占着桶
    expires_at   TIMESTAMPTZ NOT NULL,

    CONSTRAINT ck_import_batch_status CHECK (status IN (0, 1, 2)),
    CONSTRAINT ck_import_batch_total CHECK (total >= 0)
);

COMMENT ON TABLE import_batch IS '导入批次：一次批量导入一个批次，确认后照片绑定为记录';
COMMENT ON COLUMN import_batch.status IS '0 待确认 / 1 已确认 / 2 已撤销';
COMMENT ON COLUMN import_batch.total IS '前端申领的容量；实际张数以 photo 表按 batch_id 的计数为准';
COMMENT ON COLUMN import_batch.expires_at IS '过期后由对账任务清理，释放对象存储';

-- 清理任务只扫未过期的待确认批次，部分索引让它不必全表扫描
CREATE INDEX IF NOT EXISTS idx_import_batch_pending ON import_batch (expires_at) WHERE status = 0;

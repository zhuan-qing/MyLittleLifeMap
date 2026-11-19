-- V2：草稿态（V2-C / T18）
--
-- 为什么需要：批量导入里，还没确认的组不能直接落库（name / lng / lat 仍是 NOT NULL），
-- 但也不能丢——用户可能想先存下来、回头再补名称或评分。
--
-- 为什么不用"adcode 为空"表示草稿：统计侧对无 adcode 只是跳过点亮，仍会把它算进
-- placeCount。用独立的 status 才能把"不可见"和"数据不全"这两件事分开。
--
-- 默认 1 = 正式：历史数据一条都不用清洗；草稿只由批量导入显式写入。

ALTER TABLE place
    ADD COLUMN IF NOT EXISTS status SMALLINT NOT NULL DEFAULT 1;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_place_status') THEN
        ALTER TABLE place
            ADD CONSTRAINT ck_place_status CHECK (status IN (0, 1));
    END IF;
END $$;

COMMENT ON COLUMN place.status IS '0 草稿（不进列表 / 统计 / 导出）/ 1 正式。默认 1';

-- 草稿数量很少（用户不确认才会存在），部分索引比全列索引便宜得多
CREATE INDEX IF NOT EXISTS idx_place_status ON place (status) WHERE status = 0;

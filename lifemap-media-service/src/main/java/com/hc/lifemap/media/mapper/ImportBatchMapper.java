package com.hc.lifemap.media.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hc.lifemap.media.entity.ImportBatch;
import org.apache.ibatis.annotations.Mapper;

/**
 * 批次单表 CRUD 由 {@link BaseMapper} 提供。
 *
 * <p>这里先只有一层壳：T13 只负责建表与映射，真正的查询（找最近一个待确认批次、
 * 扫过期批次）跟着 T14 / T15 的用例一起加——没有调用方的 Mapper 方法写完也不会被执行到。
 */
@Mapper
public interface ImportBatchMapper extends BaseMapper<ImportBatch> {
}

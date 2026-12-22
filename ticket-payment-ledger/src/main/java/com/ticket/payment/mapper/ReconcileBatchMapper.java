package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.ReconcileBatchEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * Mapper for t_reconcile_batch.
 */
@Mapper
public interface ReconcileBatchMapper extends BaseMapper<ReconcileBatchEntity> {

    @Select("SELECT * FROM t_reconcile_batch WHERE batch_no = #{batchNo} LIMIT 1")
    ReconcileBatchEntity selectByBatchNo(@Param("batchNo") String batchNo);

    @Update("UPDATE t_reconcile_batch " +
            "SET total_count = #{totalCount}, matched_count = #{matchedCount}, " +
            "diff_count = #{diffCount}, auto_fixed_count = #{autoFixedCount}, " +
            "status = #{status}, finished_at = #{finishedAt}, updated_at = NOW() " +
            "WHERE batch_no = #{batchNo}")
    int updateSummary(
            @Param("batchNo") String batchNo,
            @Param("totalCount") int totalCount,
            @Param("matchedCount") int matchedCount,
            @Param("diffCount") int diffCount,
            @Param("autoFixedCount") int autoFixedCount,
            @Param("status") int status,
            @Param("finishedAt") LocalDateTime finishedAt);
}

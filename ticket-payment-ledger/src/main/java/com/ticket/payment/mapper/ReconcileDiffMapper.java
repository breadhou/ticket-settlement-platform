package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.ReconcileDiffEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Mapper for t_reconcile_diff with uk_pay_diff (pay_no, diff_type) idempotency.
 */
@Mapper
public interface ReconcileDiffMapper extends BaseMapper<ReconcileDiffEntity> {

    @Select("SELECT * FROM t_reconcile_diff WHERE pay_no = #{payNo} AND diff_type = #{diffType} LIMIT 1")
    ReconcileDiffEntity selectByPayNoAndDiffType(
            @Param("payNo") String payNo,
            @Param("diffType") String diffType);

    @Update("UPDATE t_reconcile_diff " +
            "SET batch_no = #{batchNo}, handle_status = #{handleStatus}, remark = #{remark}, updated_at = NOW() " +
            "WHERE id = #{id}")
    int updateHandleResult(
            @Param("id") Long id,
            @Param("batchNo") String batchNo,
            @Param("handleStatus") int handleStatus,
            @Param("remark") String remark);
}

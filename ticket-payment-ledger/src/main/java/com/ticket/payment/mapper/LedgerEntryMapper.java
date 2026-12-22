package com.ticket.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.payment.entity.LedgerEntryEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * Append-only mapper for t_ledger_entry.
 * INVARIANT: Never UPDATE or DELETE rows in t_ledger_entry; reversals are recorded as opposite entries.
 */
@Mapper
public interface LedgerEntryMapper extends BaseMapper<LedgerEntryEntity> {

    @Select("SELECT * FROM t_ledger_entry WHERE order_no = #{orderNo} ORDER BY id ASC")
    List<LedgerEntryEntity> selectByOrderNo(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM t_ledger_entry WHERE biz_no = #{bizNo} ORDER BY id ASC")
    List<LedgerEntryEntity> selectByBizNo(@Param("bizNo") String bizNo);

    @Select("SELECT * FROM t_ledger_entry WHERE voucher_no = #{voucherNo} ORDER BY id ASC")
    List<LedgerEntryEntity> selectByVoucherNo(@Param("voucherNo") String voucherNo);
}

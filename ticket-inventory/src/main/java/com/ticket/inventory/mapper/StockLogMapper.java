package com.ticket.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.inventory.entity.StockLogEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StockLogMapper extends BaseMapper<StockLogEntity> {

    @Select("SELECT bucket_no FROM t_stock_log WHERE order_no = #{orderNo} AND op_type = #{opType} LIMIT 1")
    Integer findBucketNoByOrderNoAndOpType(@Param("orderNo") String orderNo, @Param("opType") int opType);
}

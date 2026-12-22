package com.ticket.inventory.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.inventory.entity.TicketStockBucketEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface TicketStockBucketMapper extends BaseMapper<TicketStockBucketEntity> {

    @Select("SELECT id, tier_id, bucket_no, init_stock, available_stock, frozen_stock, sold_stock, version, updated_at " +
            "FROM t_ticket_stock_bucket WHERE tier_id = #{tierId} ORDER BY bucket_no ASC")
    List<TicketStockBucketEntity> selectByTierId(@Param("tierId") Long tierId);

    @Select("SELECT id, tier_id, bucket_no, init_stock, available_stock, frozen_stock, sold_stock, version, updated_at " +
            "FROM t_ticket_stock_bucket WHERE tier_id = #{tierId} ORDER BY bucket_no ASC FOR UPDATE")
    List<TicketStockBucketEntity> selectByTierIdForUpdate(@Param("tierId") Long tierId);

    @Insert("INSERT INTO t_ticket_stock_bucket " +
            "(tier_id, bucket_no, init_stock, available_stock, frozen_stock, sold_stock, version, updated_at) " +
            "VALUES (#{tierId}, #{bucketNo}, #{initStock}, #{availableStock}, 0, 0, 0, NOW()) " +
            "ON DUPLICATE KEY UPDATE " +
            "init_stock = VALUES(init_stock), available_stock = VALUES(available_stock), " +
            "frozen_stock = 0, sold_stock = 0, version = version + 1, updated_at = NOW()")
    int upsertBucket(
            @Param("tierId") Long tierId,
            @Param("bucketNo") int bucketNo,
            @Param("initStock") int initStock,
            @Param("availableStock") int availableStock);

    @Update("UPDATE t_ticket_stock_bucket " +
            "SET available_stock = available_stock - #{count}, " +
            "    frozen_stock = frozen_stock + #{count}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE tier_id = #{tierId} AND bucket_no = #{bucketNo} AND available_stock >= #{count}")
    int freezeStock(@Param("tierId") Long tierId, @Param("bucketNo") int bucketNo, @Param("count") int count);

    @Update("UPDATE t_ticket_stock_bucket " +
            "SET available_stock = available_stock + #{count}, " +
            "    frozen_stock = frozen_stock - #{count}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE tier_id = #{tierId} AND bucket_no = #{bucketNo} AND frozen_stock >= #{count}")
    int rollbackStock(@Param("tierId") Long tierId, @Param("bucketNo") int bucketNo, @Param("count") int count);

    @Update("UPDATE t_ticket_stock_bucket " +
            "SET frozen_stock = frozen_stock - #{count}, " +
            "    sold_stock = sold_stock + #{count}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE tier_id = #{tierId} AND bucket_no = #{bucketNo} AND frozen_stock >= #{count}")
    int confirmStock(@Param("tierId") Long tierId, @Param("bucketNo") int bucketNo, @Param("count") int count);

    @Update("UPDATE t_ticket_stock_bucket " +
            "SET available_stock = available_stock - #{amount}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE tier_id = #{tierId} AND bucket_no = #{bucketNo} AND available_stock >= #{amount}")
    int deductAvailableForMerge(@Param("tierId") Long tierId, @Param("bucketNo") int bucketNo, @Param("amount") int amount);

    @Update("UPDATE t_ticket_stock_bucket " +
            "SET available_stock = available_stock + #{amount}, " +
            "    version = version + 1, updated_at = NOW() " +
            "WHERE tier_id = #{tierId} AND bucket_no = #{bucketNo}")
    int addAvailableForMerge(@Param("tierId") Long tierId, @Param("bucketNo") int bucketNo, @Param("amount") int amount);

    @Select("SELECT COALESCE(SUM(available_stock), 0) FROM t_ticket_stock_bucket WHERE tier_id = #{tierId}")
    Integer sumAvailableStockByTierId(@Param("tierId") Long tierId);
}

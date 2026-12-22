package com.ticket.payment.service;

import com.ticket.common.core.id.SnowflakeIdGenerator;
import com.ticket.common.core.money.MoneyUtils;
import com.ticket.payment.entity.LedgerEntryEntity;
import com.ticket.payment.mapper.LedgerEntryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Immutable double-entry accounting ledger service (t_ledger_entry).
 * Enforces two iron laws from specs/01 section 7:
 * 1. Append-only (INSERT only; reversals create opposite entries).
 * 2. Strict Debit == Credit balance per voucher with strictly positive integer fen amounts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DoubleEntryLedgerService {

    public static final String ACCOUNT_CHANNEL_RECEIVABLE = "CHANNEL_RECEIVABLE";
    public static final String ACCOUNT_PLATFORM_ESCROW = "PLATFORM_ESCROW";

    public static final String DIR_DEBIT = "DEBIT";
    public static final String DIR_CREDIT = "CREDIT";

    public static final String BIZ_TYPE_PAY = "PAY";
    public static final String BIZ_TYPE_REFUND = "REFUND";

    private final LedgerEntryMapper ledgerEntryMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;

    /**
     * Records payment inflow entries:
     * DEBIT  CHANNEL_RECEIVABLE (+amountFen)
     * CREDIT PLATFORM_ESCROW    (+amountFen)
     */
    public String recordPaymentEntries(String payNo, String orderNo, long amountFen) {
        MoneyUtils.assertPositive(amountFen, "payment amountFen");
        String voucherNo = snowflakeIdGenerator.nextIdWithPrefix("VCH");
        LocalDateTime now = LocalDateTime.now();

        LedgerEntryEntity debit = LedgerEntryEntity.builder()
                .voucherNo(voucherNo)
                .bizType(BIZ_TYPE_PAY)
                .bizNo(payNo)
                .orderNo(orderNo)
                .accountCode(ACCOUNT_CHANNEL_RECEIVABLE)
                .direction(DIR_DEBIT)
                .amountFen(amountFen)
                .createdAt(now)
                .build();

        LedgerEntryEntity credit = LedgerEntryEntity.builder()
                .voucherNo(voucherNo)
                .bizType(BIZ_TYPE_PAY)
                .bizNo(payNo)
                .orderNo(orderNo)
                .accountCode(ACCOUNT_PLATFORM_ESCROW)
                .direction(DIR_CREDIT)
                .amountFen(amountFen)
                .createdAt(now)
                .build();

        persistBalancedVoucher(List.of(debit, credit));
        log.info("Recorded PAY double-entry voucher={}, payNo={}, orderNo={}, amountFen={}",
                voucherNo, payNo, orderNo, amountFen);
        return voucherNo;
    }

    /**
     * Records reverse refund entries to zero out net escrow balance:
     * DEBIT  PLATFORM_ESCROW    (+refundAmountFen)
     * CREDIT CHANNEL_RECEIVABLE (+refundAmountFen)
     */
    public String recordRefundReversalEntries(String refundNo, String orderNo, long refundAmountFen) {
        MoneyUtils.assertPositive(refundAmountFen, "refundAmountFen");
        String voucherNo = snowflakeIdGenerator.nextIdWithPrefix("VCH");
        LocalDateTime now = LocalDateTime.now();

        LedgerEntryEntity debit = LedgerEntryEntity.builder()
                .voucherNo(voucherNo)
                .bizType(BIZ_TYPE_REFUND)
                .bizNo(refundNo)
                .orderNo(orderNo)
                .accountCode(ACCOUNT_PLATFORM_ESCROW)
                .direction(DIR_DEBIT)
                .amountFen(refundAmountFen)
                .createdAt(now)
                .build();

        LedgerEntryEntity credit = LedgerEntryEntity.builder()
                .voucherNo(voucherNo)
                .bizType(BIZ_TYPE_REFUND)
                .bizNo(refundNo)
                .orderNo(orderNo)
                .accountCode(ACCOUNT_CHANNEL_RECEIVABLE)
                .direction(DIR_CREDIT)
                .amountFen(refundAmountFen)
                .createdAt(now)
                .build();

        persistBalancedVoucher(List.of(debit, credit));
        log.info("Recorded REFUND reversal voucher={}, refundNo={}, orderNo={}, amountFen={}",
                voucherNo, refundNo, orderNo, refundAmountFen);
        return voucherNo;
    }

    /**
     * Verifies debit == credit invariant for a voucher before persisting each entry idempotently.
     */
    public void persistBalancedVoucher(List<LedgerEntryEntity> entries) {
        assertBalanced(entries);
        for (LedgerEntryEntity entry : entries) {
            try {
                ledgerEntryMapper.insert(entry);
            } catch (DuplicateKeyException ex) {
                log.info("Idempotent skip for existing ledger entry: bizNo={}, account={}, direction={}",
                        entry.getBizNo(), entry.getAccountCode(), entry.getDirection());
            }
        }
    }

    public static void assertBalanced(List<LedgerEntryEntity> entries) {
        if (entries == null || entries.size() < 2) {
            throw new IllegalArgumentException("Double-entry voucher must contain at least 2 entries");
        }
        long debitSum = 0L;
        long creditSum = 0L;
        for (LedgerEntryEntity entry : entries) {
            if (entry.getAmountFen() == null || entry.getAmountFen() <= 0L) {
                throw new IllegalArgumentException("Ledger entry amountFen must be > 0");
            }
            if (DIR_DEBIT.equals(entry.getDirection())) {
                debitSum = MoneyUtils.add(debitSum, entry.getAmountFen());
            } else if (DIR_CREDIT.equals(entry.getDirection())) {
                creditSum = MoneyUtils.add(creditSum, entry.getAmountFen());
            } else {
                throw new IllegalArgumentException("Unknown ledger direction: " + entry.getDirection());
            }
        }
        if (debitSum != creditSum || debitSum <= 0L) {
            throw new IllegalStateException(
                    "Double-entry ledger imbalance! debitSum=" + debitSum + ", creditSum=" + creditSum);
        }
    }

    /**
     * Computes net PLATFORM_ESCROW liability balance across a list of entries (CREDIT - DEBIT).
     * For a paid-then-refunded order, net escrow MUST equal 0.
     */
    public static long calculateNetEscrowFen(List<LedgerEntryEntity> entries) {
        long net = 0L;
        for (LedgerEntryEntity entry : entries) {
            if (ACCOUNT_PLATFORM_ESCROW.equals(entry.getAccountCode())) {
                if (DIR_CREDIT.equals(entry.getDirection())) {
                    net = MoneyUtils.add(net, entry.getAmountFen());
                } else if (DIR_DEBIT.equals(entry.getDirection())) {
                    net = MoneyUtils.subtract(net, entry.getAmountFen());
                }
            }
        }
        return net;
    }
}

package com.ticket.inventory.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs side-effect actions (Redis cleanup, cache eviction, Lua rollback) strictly after
 * DB transaction commit when a transaction synchronization is active, or immediately otherwise.
 */
@Slf4j
public final class TransactionAfterCommitSupport {

    private TransactionAfterCommitSupport() {
    }

    public static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safeRun(action);
                }
            });
        } else {
            safeRun(action);
        }
    }

    private static void safeRun(Runnable action) {
        try {
            action.run();
        } catch (Exception ex) {
            log.error("Post-commit action failed", ex);
        }
    }
}

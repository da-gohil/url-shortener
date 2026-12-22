package com.darshangohil.urlshortener.domain.services;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Buffers clicks in memory and adds them to the database once a second, so a redirect
 * never waits on a write and a viral link costs one UPDATE per second per instance
 * instead of one per visit.
 *
 * <p>The trade-off: counts in the database lag by up to a second, and a crash (not a
 * normal shutdown, which flushes) loses up to a second of this instance's clicks.
 */
@Component
public class ClickCounter {

    private static final Logger log = LoggerFactory.getLogger(ClickCounter.class);
    private static final String ADD_CLICKS = "UPDATE short_urls SET click_count = click_count + ? WHERE id = ?";

    // merge and remove are atomic per key, so a click recorded during a flush either goes
    // out with it or stays for the next one; it is never lost or counted twice
    private final Map<Long, Long> pending = new ConcurrentHashMap<>();
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transaction;
    private final Counter flushed = Metrics.counter("clicks.flushed");
    private final Counter flushFailures = Metrics.counter("clicks.flush.failures");

    public ClickCounter(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void record(Long shortUrlId) {
        pending.merge(shortUrlId, 1L, Long::sum);
    }

    /**
     * Writes every pending count in one batch and one transaction. If the database is
     * unavailable the counts go back into the buffer for the next try. The buffer holds
     * one entry per clicked link, not per click, so an outage grows it only up to the
     * number of distinct links visited.
     */
    @Scheduled(fixedDelay = 1000)
    @PreDestroy
    public synchronized void flush() {
        // sorted, so instances flushing at once lock rows in the same order and can't deadlock
        Map<Long, Long> batch = new TreeMap<>();
        for (Long id : pending.keySet()) {
            Long clicks = pending.remove(id);
            if (clicks != null) {
                batch.put(id, clicks);
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        try {
            transaction.executeWithoutResult(status -> jdbcTemplate.batchUpdate(ADD_CLICKS, batch.entrySet(),
                    batch.size(), (statement, row) -> {
                        statement.setLong(1, row.getValue());
                        statement.setLong(2, row.getKey());
                    }));
            flushed.increment(batch.values().stream().mapToLong(Long::longValue).sum());
        } catch (RuntimeException e) {
            // not just DataAccessException: an unreachable database fails as the transaction
            // opens, with CannotCreateTransactionException, and those clicks must not be lost
            batch.forEach((id, clicks) -> pending.merge(id, clicks, Long::sum));
            flushFailures.increment();
            log.warn("Click flush failed; keeping counts for {} links for the next try", batch.size(), e);
        }
    }
}

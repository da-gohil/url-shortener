package com.darshangohil.urlshortener.domain.services;

import com.darshangohil.urlshortener.domain.models.CachedLink;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Cache-aside in Redis for the redirect path: look here first, fill on a miss, and drop
 * the entry after any change to the link commits.
 *
 * <p>Redis is an optimisation, never a dependency: if it is slow or down every call
 * falls through to the database (see {@code spring.data.redis.timeout}) and the miss
 * shows up in the {@code cache.requests{result=error}} metric.
 */
@Component
public class LinkCache {

    private static final Logger log = LoggerFactory.getLogger(LinkCache.class);
    private static final String PREFIX = "link:";
    private static final Duration MAX_TTL = Duration.ofHours(1);

    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final Counter hits = Metrics.counter("cache.requests", "result", "hit");
    private final Counter misses = Metrics.counter("cache.requests", "result", "miss");
    private final Counter errors = Metrics.counter("cache.requests", "result", "error");

    /** @param enabled off only to measure the app without the cache */
    public LinkCache(StringRedisTemplate redis, @Value("${app.cache.enabled:true}") boolean enabled) {
        this.redis = redis;
        this.enabled = enabled;
    }

    public Optional<CachedLink> get(String shortKey) {
        if (!enabled) {
            return Optional.empty();
        }
        String value;
        try {
            value = redis.opsForValue().get(PREFIX + shortKey);
        } catch (DataAccessException e) {
            errors.increment();
            log.debug("Redis read failed for {}; using the database", shortKey, e);
            return Optional.empty();
        }
        (value == null ? misses : hits).increment();
        return Optional.ofNullable(value).map(CachedLink::decode);
    }

    /** Caches for an hour, or until the link expires if that's sooner. */
    public void put(String shortKey, CachedLink link) {
        if (!enabled) {
            return;
        }
        Duration ttl = MAX_TTL;
        if (link.expiresAt() != null) {
            Duration left = Duration.between(Instant.now(), link.expiresAt());
            if (left.toMillis() <= 0) {
                return;
            }
            ttl = left.compareTo(MAX_TTL) < 0 ? left : MAX_TTL;
        }
        try {
            redis.opsForValue().set(PREFIX + shortKey, link.encode(), ttl);
        } catch (DataAccessException e) {
            errors.increment();
            log.debug("Redis write failed for {}", shortKey, e);
        }
    }

    /**
     * Drops the entry once the surrounding transaction commits (or now, outside one).
     * Dropping it earlier would let a concurrent miss cache the old row again.
     */
    public void evictAfterCommit(String shortKey) {
        if (!enabled) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            evict(shortKey);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                evict(shortKey);
            }
        });
    }

    private void evict(String shortKey) {
        try {
            redis.delete(PREFIX + shortKey);
        } catch (DataAccessException e) {
            errors.increment();
            // the old entry may survive until its TTL if Redis kept it through the outage
            log.warn("Redis delete failed for {}; a stale entry may live up to {}", shortKey, MAX_TTL, e);
        }
    }
}

package com.darshangohil.urlshortener.domain.services;

import com.darshangohil.urlshortener.domain.entities.ShortUrl;
import com.darshangohil.urlshortener.domain.models.CachedLink;
import com.darshangohil.urlshortener.domain.repository.ShortUrlRepository;
import com.darshangohil.urlshortener.support.TestFixtures;
import com.darshangohil.urlshortener.support.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** The redirect cache against a real Redis, plus a Redis that isn't there at all. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LinkCacheIntegrationTest {

    @Autowired LinkCache linkCache;
    @Autowired StringRedisTemplate redis;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired ShortUrlService shortUrlService;
    @Autowired ShortUrlRepository shortUrlRepository;

    private Long createdId;

    @AfterEach
    void cleanUp() {
        redis.delete(redis.keys("link:*"));
        if (createdId != null) {
            shortUrlRepository.deleteById(createdId);
        }
    }

    @Test
    void aStoredLinkComesBack() {
        var link = new CachedLink(1L, "https://example.com/", false, null, false, null);
        linkCache.put("rtKey01", link);

        assertThat(linkCache.get("rtKey01")).contains(link);
        assertThat(linkCache.get("absent1")).isEmpty();
    }

    @Test
    void entriesLiveAtMostAnHour() {
        linkCache.put("ttlKey1", new CachedLink(1L, "https://example.com/", false, null, false, null));

        assertThat(redis.getExpire("link:ttlKey1", TimeUnit.SECONDS)).isBetween(3500L, 3600L);
    }

    @Test
    void anEntryNeverOutlivesItsLink() {
        var expiresSoon = Instant.now().plus(Duration.ofMinutes(2));
        linkCache.put("ttlKey2", new CachedLink(1L, "https://example.com/", false, null, false, expiresSoon));

        assertThat(redis.getExpire("link:ttlKey2", TimeUnit.SECONDS)).isBetween(1L, 120L);
    }

    @Test
    void anExpiredLinkIsNotCached() {
        linkCache.put("ttlKey3", new CachedLink(1L, "https://example.com/", false, null, false,
                Instant.now().minusSeconds(1)));

        assertThat(redis.hasKey("link:ttlKey3")).isFalse();
    }

    @Test
    void inATransactionTheEntryIsDroppedOnlyAfterCommit() {
        linkCache.put("evKey01", new CachedLink(1L, "https://example.com/", false, null, false, null));

        transactionTemplate.executeWithoutResult(status -> {
            linkCache.evictAfterCommit("evKey01");
            // dropping it now would let a concurrent miss re-cache the row before it changes
            assertThat(redis.hasKey("link:evKey01")).isTrue();
        });

        assertThat(redis.hasKey("link:evKey01")).isFalse();
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void disablingALinkStopsItRedirectingFromTheCacheAtOnce() {
        ShortUrl shortUrl = shortUrlRepository.save(TestFixtures.shortUrl(null, "cacheDis", false, null));
        createdId = shortUrl.getId();
        assertThat(shortUrlService.accessOriginalUrl("cacheDis", null)).isPresent();
        assertThat(redis.hasKey("link:cacheDis")).isTrue();

        shortUrlService.setDisabled(createdId, true);

        assertThat(redis.hasKey("link:cacheDis")).isFalse();
        assertThat(shortUrlService.accessOriginalUrl("cacheDis", null)).isEmpty();
    }

    @Test
    void withRedisDownEveryCallFallsThroughQuickly() throws Exception {
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", closedPort),
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(100)).build());
        factory.afterPropertiesSet();
        var deadCache = new LinkCache(new StringRedisTemplate(factory), true);
        var link = new CachedLink(1L, "https://example.com/", false, null, false, null);
        try {
            long start = System.nanoTime();
            assertThatCode(() -> {
                assertThat(deadCache.get("anyKey1")).isEmpty();
                deadCache.put("anyKey1", link);
                deadCache.evictAfterCommit("anyKey1");
            }).doesNotThrowAnyException();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        } finally {
            factory.destroy();
        }
    }

    @Test
    void whenDisabledTheCacheStoresNothing() {
        var off = new LinkCache(redis, false);
        off.put("offKey1", new CachedLink(1L, "https://example.com/", false, null, false, null));

        assertThat(redis.hasKey("link:offKey1")).isFalse();
        assertThat(off.get("offKey1")).isEmpty();
    }
}

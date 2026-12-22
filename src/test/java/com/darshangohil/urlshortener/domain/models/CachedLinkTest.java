package com.darshangohil.urlshortener.domain.models;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class CachedLinkTest {

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    @Test
    void survivesTheRoundTripThroughItsCacheForm() {
        var link = new CachedLink(42L, "https://example.com/a|b?c=1|2", true, 7L, true,
                Instant.parse("2027-01-01T00:00:00.123Z"));

        assertThat(CachedLink.decode(link.encode())).isEqualTo(link);
    }

    @Test
    void survivesTheRoundTripWithoutOwnerOrExpiry() {
        var link = new CachedLink(42L, "https://example.com/", false, null, false, null);

        assertThat(CachedLink.decode(link.encode())).isEqualTo(link);
    }

    @Test
    void aPublicLinkResolvesForEveryone() {
        var link = new CachedLink(1L, "https://example.com/", false, 7L, false, null);

        assertThat(link.resolvesFor(null, NOW)).isTrue();
        assertThat(link.resolvesFor(8L, NOW)).isTrue();
    }

    @Test
    void aPrivateLinkResolvesOnlyForItsOwner() {
        var link = new CachedLink(1L, "https://example.com/", true, 7L, false, null);

        assertThat(link.resolvesFor(7L, NOW)).isTrue();
        assertThat(link.resolvesFor(8L, NOW)).isFalse();
        assertThat(link.resolvesFor(null, NOW)).isFalse();
    }

    @Test
    void anExpiredOrDisabledLinkResolvesForNobody() {
        var expired = new CachedLink(1L, "https://example.com/", false, 7L, false, NOW);
        var disabled = new CachedLink(1L, "https://example.com/", false, 7L, true, null);

        assertThat(expired.resolvesFor(7L, NOW)).isFalse();
        assertThat(disabled.resolvesFor(7L, NOW)).isFalse();
    }
}

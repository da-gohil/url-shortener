package com.darshangohil.urlshortener.domain.models;

import com.darshangohil.urlshortener.domain.entities.ShortUrl;

import java.time.Instant;
import java.util.Objects;

/**
 * What a redirect needs to know about a link. The cache stores this, not a yes/no
 * answer, so the private/expired/disabled checks still run on every request.
 *
 * @param ownerId   {@code null} for a link created anonymously
 * @param expiresAt {@code null} for a link that never expires
 */
public record CachedLink(Long id, String originalUrl, boolean isPrivate, Long ownerId,
                         boolean disabled, Instant expiresAt) {

    public static CachedLink from(ShortUrl shortUrl) {
        return new CachedLink(shortUrl.getId(), shortUrl.getOriginalUrl(),
                Boolean.TRUE.equals(shortUrl.getIsPrivate()),
                shortUrl.getCreatedBy() == null ? null : shortUrl.getCreatedBy().getId(),
                Boolean.TRUE.equals(shortUrl.getDisabled()), shortUrl.getExpiresAt());
    }

    /**
     * Whether the link redirects for this viewer. Unknown, expired, disabled and other
     * people's private links all look the same to the caller, so a private key cannot
     * be confirmed by probing for it.
     */
    public boolean resolvesFor(Long userId, Instant now) {
        return (expiresAt == null || expiresAt.isAfter(now))
                && !disabled
                && (!isPrivate || (userId != null && Objects.equals(ownerId, userId)));
    }

    /** id|owner|private|disabled|expiry millis|url. The URL goes last, so a '|' in it is harmless. */
    public String encode() {
        return String.join("|", String.valueOf(id), ownerId == null ? "" : ownerId.toString(),
                isPrivate ? "1" : "0", disabled ? "1" : "0",
                expiresAt == null ? "" : String.valueOf(expiresAt.toEpochMilli()), originalUrl);
    }

    public static CachedLink decode(String value) {
        String[] parts = value.split("\\|", 6);
        return new CachedLink(Long.valueOf(parts[0]), parts[5], parts[2].equals("1"),
                parts[1].isEmpty() ? null : Long.valueOf(parts[1]), parts[3].equals("1"),
                parts[4].isEmpty() ? null : Instant.ofEpochMilli(Long.parseLong(parts[4])));
    }
}

package com.darshangohil.urlshortener.web.security;

import com.darshangohil.urlshortener.RateLimitProperties;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Caps redirects per IP address per minute. Unknown keys miss the cache and reach the
 * database, so a scanner guessing keys would otherwise put its whole request rate on
 * Postgres. Real visitors never come close to the limit.
 *
 * <p>shortcut: counted per instance and per IP, so a botnet spread over many addresses
 * gets through; a shared limiter (e.g. in Redis) or a Bloom filter of existing keys is
 * the upgrade when that matters.
 */
@Component
public class RedirectLimiter {

    private final FixedWindowRateLimiter limiter;
    private final RateLimitProperties properties;

    public RedirectLimiter(RateLimitProperties properties) {
        this.properties = properties;
        this.limiter = new FixedWindowRateLimiter("redirect", Duration.ofMinutes(1), Clock.systemUTC());
    }

    public FixedWindowRateLimiter.Status attempt(String clientIp) {
        return limiter.hit("ip:" + clientIp, properties.redirectsPerIpPerMinute());
    }
}

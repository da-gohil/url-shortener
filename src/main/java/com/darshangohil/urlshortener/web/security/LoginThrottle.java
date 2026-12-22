package com.darshangohil.urlshortener.web.security;

import com.darshangohil.urlshortener.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;

/**
 * Locks out repeated failed sign-ins, per email address and per IP address, for a
 * while. {@link LoginThrottleFilter} counts every attempt before the password is looked
 * at, in one atomic step, so a burst of parallel guesses can't all slip in before the
 * first failure is recorded. A correct password then hands its attempt back.
 *
 * <p>Trade-off: someone who knows your email can lock you out for the lockout period
 * by failing on purpose. That's the usual price of per-account lockout, and the period
 * is short.
 */
@Component
public class LoginThrottle {

    private static final Logger log = LoggerFactory.getLogger(LoginThrottle.class);

    private final FixedWindowRateLimiter limiter;
    private final RateLimitProperties properties;

    // two constructors, so Spring needs telling which one; the other takes a Clock for tests
    @Autowired
    public LoginThrottle(RateLimitProperties properties) {
        this(properties, Clock.systemUTC());
    }

    LoginThrottle(RateLimitProperties properties, Clock clock) {
        this.properties = properties;
        this.limiter = new FixedWindowRateLimiter("login", Duration.ofMinutes(properties.loginLockoutMinutes()), clock);
    }

    /** Counts one sign-in attempt; limited if the email or the IP is over its allowance. */
    public FixedWindowRateLimiter.Status attempt(String email, String clientIp) {
        var byIp = limiter.hit(ipKey(clientIp), properties.loginFailuresPerIp());
        // a locked-out IP must not keep counting against accounts, or it could lock out anyone
        if (byIp.limited()) {
            return byIp;
        }
        return limiter.hit(accountKey(email), properties.loginFailuresPerAccount());
    }

    @EventListener
    public void onFailure(AuthenticationFailureBadCredentialsEvent event) {
        log.info("Failed sign-in for {} from {}", event.getAuthentication().getName(),
                clientIp(event.getAuthentication().getDetails()));
    }

    /** A correct password clears that account's failures and gives the IP its attempt back. */
    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        limiter.reset(accountKey(event.getAuthentication().getName()));
        String ip = clientIp(event.getAuthentication().getDetails());
        if (ip != null) {
            limiter.release(ipKey(ip));
        }
    }

    private static String accountKey(String email) {
        return "email:" + (email == null ? "" : email.strip().toLowerCase(Locale.ROOT));
    }

    private static String ipKey(String ip) {
        return "ip:" + ip;
    }

    private static String clientIp(Object details) {
        return details instanceof WebAuthenticationDetails web ? web.getRemoteAddress() : null;
    }
}

package com.darshangohil.urlshortener.web.security;

import com.darshangohil.urlshortener.RateLimitProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class LoginThrottleTest {

    private final FixedWindowRateLimiterTest.TestClock clock = new FixedWindowRateLimiterTest.TestClock();
    // 3 attempts per account, 5 per IP, locked for 15 minutes
    private final LoginThrottle throttle = new LoginThrottle(new RateLimitProperties(10, 100, 3, 5, 15, 5, 600), clock);

    @Test
    void anAccountIsLockedAfterItsAttempts() {
        attempts("john@example.com", "10.0.0.1", 3);

        var status = throttle.attempt("John@Example.com", "10.0.0.99");
        assertThat(status.limited()).isTrue();
        assertThat(status.retryAfterMinutes()).isEqualTo(15);
        // someone else signing in from the same place is fine
        assertThat(throttle.attempt("jane@example.com", "10.0.0.1").limited()).isFalse();
    }

    @Test
    void anIpIsLockedAfterAttemptsAcrossManyAccounts() {
        for (int i = 0; i < 5; i++) {
            attempts("user" + i + "@example.com", "10.0.0.1", 1);
        }

        assertThat(throttle.attempt("fresh@example.com", "10.0.0.1").limited()).isTrue();
        assertThat(throttle.attempt("fresh@example.com", "10.0.0.2").limited()).isFalse();
    }

    @Test
    void aLockedIpCannotGoOnLockingOtherAccounts() {
        attempts("spray@example.com", "10.0.0.1", 5);           // the IP's whole allowance
        attempts("victim@example.com", "10.0.0.1", 10);         // all refused by the IP lock

        assertThat(throttle.attempt("victim@example.com", "10.0.0.2").limited()).isFalse();
    }

    @Test
    void theLockLiftsAfterTheLockoutPeriod() {
        attempts("john@example.com", "10.0.0.1", 3);

        clock.advance(Duration.ofMinutes(15));

        assertThat(throttle.attempt("john@example.com", "10.0.0.1").limited()).isFalse();
    }

    @Test
    void aSuccessfulSignInClearsTheAccountAndReturnsOneIpAttempt() {
        attempts("john@example.com", "10.0.0.1", 2);
        succeed("john@example.com", "10.0.0.1");   // attempt 3 for the IP, handed back
        attempts("john@example.com", "10.0.0.1", 3);

        // the account starts over; the IP has used 2 + 3 = 5 of its 5
        assertThat(throttle.attempt("other@example.com", "10.0.0.1").limited()).isTrue();
        assertThat(throttle.attempt("john@example.com", "10.0.0.2").limited()).isTrue();
    }

    @Test
    void aBurstOfParallelGuessesIsCappedAtTheLimit() throws Exception {
        int guesses = 30;
        ExecutorService pool = Executors.newFixedThreadPool(guesses);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < guesses; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return throttle.attempt("john@example.com", "10.0.0." + Thread.currentThread().threadId()).limited();
                }));
            }
            start.countDown();
            int allowed = 0;
            for (Future<Boolean> result : results) {
                allowed += result.get() ? 0 : 1;
            }
            // only 3 guesses reach the password check, however many arrive at once
            assertThat(allowed).isEqualTo(3);
        } finally {
            pool.shutdown();
        }
    }

    private void attempts(String email, String ip, int times) {
        for (int i = 0; i < times; i++) {
            throttle.attempt(email, ip);
        }
    }

    private void succeed(String email, String ip) {
        throttle.attempt(email, ip);
        throttle.onSuccess(new AuthenticationSuccessEvent(signedIn(email, ip)));
    }

    private static UsernamePasswordAuthenticationToken signedIn(String email, String ip) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        var token = UsernamePasswordAuthenticationToken.authenticated(email, null, List.of());
        token.setDetails(new WebAuthenticationDetails(request));
        return token;
    }
}

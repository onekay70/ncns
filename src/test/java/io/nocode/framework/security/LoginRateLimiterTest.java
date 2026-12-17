package io.nocode.framework.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginRateLimiterTest {

    private static final String IP = "203.0.113.10";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

    @Test
    void blocksAfterFiveFailedAttemptsForFifteenMinutes() {
        LoginRateLimiter limiter = new LoginRateLimiter(5, Duration.ofMinutes(15), clock);

        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
            assertThatCode(() -> limiter.checkAllowed(IP, "alice")).doesNotThrowAnyException();
        }
        limiter.recordFailure(IP, "alice");

        assertThatThrownBy(() -> limiter.checkAllowed(IP, "alice"))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(900));

        clock.advance(Duration.ofMinutes(14).plusSeconds(59));
        assertThatThrownBy(() -> limiter.checkAllowed(IP, "alice"))
                .isInstanceOfSatisfying(TooManyRequestsException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(1));

        clock.advance(Duration.ofSeconds(1));
        assertThatCode(() -> limiter.checkAllowed(IP, "alice")).doesNotThrowAnyException();

        // After the block expires the counter starts fresh.
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
        }
        assertThatCode(() -> limiter.checkAllowed(IP, "alice")).doesNotThrowAnyException();
    }

    @Test
    void successfulLoginResetsFailures() {
        LoginRateLimiter limiter = new LoginRateLimiter(5, Duration.ofMinutes(15), clock);

        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
        }
        limiter.reset(IP, "alice");
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
        }

        assertThatCode(() -> limiter.checkAllowed(IP, "alice")).doesNotThrowAnyException();
    }

    @Test
    void scopeIsPerIpAndNormalizedUsername() {
        LoginRateLimiter limiter = new LoginRateLimiter(5, Duration.ofMinutes(15), clock);

        limiter.recordFailure(IP, " Alice ");
        limiter.recordFailure(IP, "alice");
        limiter.recordFailure(IP, "ALICE");
        limiter.recordFailure(IP, "alice");
        limiter.recordFailure(IP, "alice");

        assertThatThrownBy(() -> limiter.checkAllowed(IP, "alice"))
                .isInstanceOf(TooManyRequestsException.class);
        assertThatThrownBy(() -> limiter.checkAllowed(IP, " ALICE "))
                .isInstanceOf(TooManyRequestsException.class);

        // Other usernames from the same IP and the same username from another IP are unaffected.
        assertThatCode(() -> limiter.checkAllowed(IP, "bob")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkAllowed("198.51.100.7", "alice")).doesNotThrowAnyException();
    }

    @Test
    void failuresOlderThanTheWindowDoNotAccumulate() {
        LoginRateLimiter limiter = new LoginRateLimiter(5, Duration.ofMinutes(15), clock);

        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
        }
        clock.advance(Duration.ofMinutes(16));
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure(IP, "alice");
        }

        assertThatCode(() -> limiter.checkAllowed(IP, "alice")).doesNotThrowAnyException();
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new LoginRateLimiter(0, Duration.ofMinutes(15), clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoginRateLimiter(5, Duration.ZERO, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}

package io.nocode.framework.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Unit tests for the in-memory FIFO waiting-room state machine. */
class VirtualQueueServiceTest {

    private static final Instant T0 = Instant.parse("2026-01-01T09:00:00Z");

    private static final Duration TIMEOUT = Duration.ofMinutes(10);

    private final MutableClock clock = new MutableClock(T0);

    @Test
    void disabledQueueAdmitsEveryoneWithoutIssuingAToken() {
        VirtualQueueService service = new VirtualQueueService(false, 2, TIMEOUT, clock);

        QueueDecision first = service.evaluate(null);
        QueueDecision second = service.evaluate("some-token-that-does-not-matter-1234");

        assertThat(first.admitted()).isTrue();
        assertThat(first.token()).isNull();
        assertThat(first.setCookie()).isFalse();
        assertThat(first.status().enabled()).isFalse();
        assertThat(first.status().admitted()).isTrue();
        assertThat(first.status().status()).isEqualTo("DISABLED");
        assertThat(first.status().maxActiveUsers()).isEqualTo(2);
        assertThat(second.admitted()).isTrue();
        assertThat(second.token()).isNull();
        assertThat(service.activeCount()).isZero();
        assertThat(service.waitingCount()).isZero();
    }

    @Test
    void admitsUpToCapacityThenQueuesInArrivalOrder() {
        VirtualQueueService service = new VirtualQueueService(true, 2, TIMEOUT, clock);

        QueueDecision a = service.evaluate(null);
        QueueDecision b = service.evaluate(null);

        assertThat(a.admitted()).isTrue();
        assertThat(a.token()).isNotBlank();
        assertThat(a.setCookie()).isTrue();
        assertThat(a.status().status()).isEqualTo("ADMITTED");
        assertThat(a.status().position()).isNull();
        assertThat(a.status().activeUsers()).isEqualTo(1);
        assertThat(b.admitted()).isTrue();
        assertThat(b.status().activeUsers()).isEqualTo(2);
        assertThat(b.status().queueLength()).isZero();

        QueueDecision w1 = service.evaluate(null);
        QueueDecision w2 = service.evaluate(null);

        assertThat(w1.admitted()).isFalse();
        assertThat(w1.setCookie()).isTrue();
        assertThat(w1.status().enabled()).isTrue();
        assertThat(w1.status().status()).isEqualTo("WAITING");
        assertThat(w1.status().position()).isEqualTo(1);
        assertThat(w1.status().ahead()).isZero();
        assertThat(w1.status().queueLength()).isEqualTo(1);
        assertThat(w1.status().activeUsers()).isEqualTo(2);
        assertThat(w1.status().maxActiveUsers()).isEqualTo(2);
        assertThat(w1.status().pollIntervalSeconds()).isEqualTo(5);
        assertThat(w1.status().sessionTimeoutSeconds()).isEqualTo(600);
        // ceil(1 * 600 / 2)
        assertThat(w1.status().estimatedWaitSeconds()).isEqualTo(300);

        assertThat(w2.admitted()).isFalse();
        assertThat(w2.status().position()).isEqualTo(2);
        assertThat(w2.status().ahead()).isEqualTo(1);
        assertThat(w2.status().queueLength()).isEqualTo(2);
        assertThat(w2.status().estimatedWaitSeconds()).isEqualTo(600);

        // Polling again keeps the original place and does not re-issue the cookie.
        QueueDecision w1Again = service.evaluate(w1.token());
        assertThat(w1Again.admitted()).isFalse();
        assertThat(w1Again.token()).isEqualTo(w1.token());
        assertThat(w1Again.setCookie()).isFalse();
        assertThat(w1Again.status().position()).isEqualTo(1);
        assertThat(w1Again.status().queueLength()).isEqualTo(2);

        // An admitted token slides its expiry and is not queued a second time.
        clock.advance(Duration.ofMinutes(3));
        QueueDecision aAgain = service.evaluate(a.token());
        assertThat(aAgain.admitted()).isTrue();
        assertThat(aAgain.token()).isEqualTo(a.token());
        assertThat(aAgain.setCookie()).isTrue();
        assertThat(aAgain.status().activeUsers()).isEqualTo(2);
        assertThat(aAgain.status().queueLength()).isEqualTo(2);
        assertThat(service.activeCount()).isEqualTo(2);
        assertThat(service.waitingCount()).isEqualTo(2);
    }

    @Test
    void expiredSeatAdmitsHeadOfQueueInFifoOrder() {
        VirtualQueueService service = new VirtualQueueService(true, 1, TIMEOUT, clock);

        QueueDecision a = service.evaluate(null);
        QueueDecision b = service.evaluate(null);
        QueueDecision c = service.evaluate(null);
        assertThat(a.admitted()).isTrue();
        assertThat(b.admitted()).isFalse();
        assertThat(c.admitted()).isFalse();
        assertThat(b.status().position()).isEqualTo(1);
        assertThat(c.status().position()).isEqualTo(2);
        assertThat(b.status().estimatedWaitSeconds()).isEqualTo(600);

        // Waiting visitors keep polling every few seconds, which keeps their place fresh.
        clock.advance(Duration.ofMinutes(5));
        assertThat(service.evaluate(b.token()).status().position()).isEqualTo(1);
        assertThat(service.evaluate(c.token()).status().position()).isEqualTo(2);

        // A's seat expired at the 10 minute mark; B and C polled 5 minutes in.
        clock.advance(Duration.ofMinutes(5).plusSeconds(30));

        QueueDecision bPoll = service.evaluate(b.token());
        assertThat(bPoll.admitted()).isTrue();
        assertThat(bPoll.token()).isEqualTo(b.token());
        assertThat(bPoll.status().activeUsers()).isEqualTo(1);
        assertThat(bPoll.status().queueLength()).isEqualTo(1);

        // C moved up to the front but still waits; A's old token now queues behind C.
        QueueDecision cPoll = service.evaluate(c.token());
        assertThat(cPoll.admitted()).isFalse();
        assertThat(cPoll.status().position()).isEqualTo(1);

        QueueDecision aAgain = service.evaluate(a.token());
        assertThat(aAgain.admitted()).isFalse();
        assertThat(aAgain.token()).isEqualTo(a.token());
        assertThat(aAgain.status().position()).isEqualTo(2);
        assertThat(aAgain.status().queueLength()).isEqualTo(2);
    }

    @Test
    void activeRequestsSlideSessionExpiry() {
        VirtualQueueService service = new VirtualQueueService(true, 2, TIMEOUT, clock);

        QueueDecision a = service.evaluate(null);
        QueueDecision b = service.evaluate(null);
        assertThat(a.admitted()).isTrue();
        assertThat(b.admitted()).isTrue();

        clock.advance(Duration.ofMinutes(6));
        assertThat(service.evaluate(a.token()).admitted()).isTrue();

        // 12 minutes after arrival: B timed out (10 min idle), A was touched 6 min ago.
        clock.advance(Duration.ofMinutes(6));
        assertThat(service.activeCount()).isEqualTo(1);

        QueueDecision c = service.evaluate(null);
        assertThat(c.admitted()).isTrue();
        assertThat(c.status().activeUsers()).isEqualTo(2);

        QueueDecision bAgain = service.evaluate(b.token());
        assertThat(bAgain.admitted()).isFalse();
        assertThat(bAgain.status().position()).isEqualTo(1);

        // A is still active 9 minutes after its last request (15 minutes after arrival).
        clock.advance(Duration.ofMinutes(3));
        assertThat(service.evaluate(a.token()).admitted()).isTrue();
    }

    @Test
    void waitingVisitorsWhoStopPollingLoseTheirPlace() {
        VirtualQueueService service = new VirtualQueueService(true, 1, TIMEOUT, clock);

        QueueDecision a = service.evaluate(null);
        QueueDecision w1 = service.evaluate(null);
        clock.advance(Duration.ofMinutes(1));
        QueueDecision w2 = service.evaluate(null);
        assertThat(a.admitted()).isTrue();
        assertThat(w1.status().position()).isEqualTo(1);
        assertThat(w2.status().position()).isEqualTo(2);

        // w1 stops polling for longer than the timeout while w2 keeps polling. The seat
        // holder and w1 are pruned; w2 is now at the head and takes the free seat, w1
        // rejoins at the tail.
        clock.advance(Duration.ofMinutes(9).plusSeconds(30));
        QueueDecision w1Again = service.evaluate(w1.token());
        assertThat(w1Again.admitted()).isFalse();
        assertThat(w1Again.status().position()).isEqualTo(1);

        assertThat(service.evaluate(w2.token()).admitted()).isTrue();
    }

    @Test
    void invalidPresentedTokensAreReplacedWithFreshOnes() {
        VirtualQueueService service = new VirtualQueueService(true, 1, TIMEOUT, clock);

        QueueDecision shortToken = service.evaluate("short");
        assertThat(shortToken.admitted()).isTrue();
        assertThat(shortToken.token()).isNotEqualTo("short").matches("^[A-Za-z0-9_-]{16,128}$");

        String huge = "x".repeat(200);
        QueueDecision hugeToken = service.evaluate(huge);
        assertThat(hugeToken.token()).isNotEqualTo(huge).matches("^[A-Za-z0-9_-]{16,128}$");
        assertThat(hugeToken.token()).isNotEqualTo(shortToken.token());

        // A syntactically valid token that was never issued is simply treated as a new arrival.
        QueueDecision validUnknown = service.evaluate("aaaaaaaaaaaaaaaaaaaaaaaa");
        assertThat(validUnknown.token()).isEqualTo("aaaaaaaaaaaaaaaaaaaaaaaa");
        assertThat(validUnknown.admitted()).isFalse();
        assertThat(validUnknown.status().position()).isEqualTo(2);
        assertThat(validUnknown.setCookie()).isFalse();
    }

    @Test
    void estimatedWaitIsNeverBelowThePollInterval() {
        VirtualQueueService service = new VirtualQueueService(true, 200, TIMEOUT, clock);
        for (int i = 0; i < 200; i++) {
            assertThat(service.evaluate(null).admitted()).isTrue();
        }
        QueueDecision firstWaiting = service.evaluate(null);
        assertThat(firstWaiting.admitted()).isFalse();
        // ceil(1 * 600 / 200) = 3 seconds, clamped up to the 5 second poll interval.
        assertThat(firstWaiting.status().estimatedWaitSeconds()).isEqualTo(5);
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new VirtualQueueService(true, 0, TIMEOUT, clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-active-users");
        assertThatThrownBy(() -> new VirtualQueueService(true, 10, Duration.ZERO, clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("session-timeout-minutes");
        assertThatThrownBy(() -> new VirtualQueueService(true, 10, Duration.ofMinutes(-1), clock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void concurrentEvaluationsNeverExceedCapacityAndLoseNoVisitor() throws Exception {
        int capacity = 5;
        int threads = 16;
        VirtualQueueService service = new VirtualQueueService(true, capacity, TIMEOUT,
                Clock.fixed(T0, ZoneOffset.UTC));

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<QueueDecision>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    QueueDecision decision = service.evaluate(null);
                    for (int i = 0; i < 25; i++) {
                        decision = service.evaluate(decision.token());
                    }
                    return decision;
                }));
            }
            start.countDown();
            List<QueueDecision> results = new ArrayList<>();
            for (Future<QueueDecision> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }

            Set<String> tokens = ConcurrentHashMap.newKeySet();
            long admitted = 0;
            long waiting = 0;
            for (QueueDecision result : results) {
                assertThat(tokens.add(result.token())).as("tokens are unique per visitor").isTrue();
                if (result.admitted()) {
                    admitted++;
                    assertThat(result.status().status()).isEqualTo("ADMITTED");
                } else {
                    waiting++;
                    assertThat(result.status().status()).isEqualTo("WAITING");
                    assertThat(result.status().position()).isBetween(1, threads - capacity);
                }
            }
            assertThat(admitted).isEqualTo(capacity);
            assertThat(waiting).isEqualTo(threads - capacity);
            // Final positions across all waiting visitors are a permutation of 1..waiting.
            List<Integer> positions = new ArrayList<>();
            results.stream().filter(r -> !r.admitted()).forEach(r -> positions.add(r.status().position()));
            Collections.sort(positions);
            assertThat(positions).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
            assertThat(service.activeCount()).isEqualTo(capacity);
            assertThat(service.waitingCount()).isEqualTo(threads - capacity);
            assertThat(results.stream().filter(QueueDecision::admitted).allMatch(r -> r.setCookie()))
                    .as("admitted responses always refresh the cookie")
                    .isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    /** Thread-confined mutable clock for the expiry tests. */
    private static final class MutableClock extends Clock {

        private final ZoneId zone = ZoneOffset.UTC;

        private Instant instant;

        MutableClock(Instant start) {
            this.instant = start;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}

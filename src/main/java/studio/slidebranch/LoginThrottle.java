package studio.slidebranch;

import com.sun.net.httpserver.HttpExchange;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

final class LoginThrottle {
    private static final int ACCOUNT_LIMIT = 5;
    private static final int SOURCE_LIMIT = 20;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    private final Clock clock;
    private final Map<InetAddress, Bucket> sources = new HashMap<>();
    private final Map<AccountSource, Bucket> accounts = new HashMap<>();
    private Instant nextCleanup = Instant.MIN;

    private record AccountSource(InetAddress address, String username) {}

    record Attempt(Bucket source, Bucket account) {}

    enum Result { FAILED, SUCCEEDED, ABORTED }

    private static final class Bucket {
        private Instant expires = Instant.MIN;
        private int failures;
        private int pending;

        long retryAfter(Instant now, int limit) {
            expire(now);
            if (failures >= limit) {
                return Math.ceilDiv(Duration.between(now, expires).toNanos(), 1_000_000_000L);
            }
            return failures + pending >= limit ? 1 : 0;
        }

        void recordFailure(Instant now) {
            expire(now);
            if (failures == 0) {
                expires = now.plus(WINDOW);
            }
            failures++;
        }

        boolean idle(Instant now) {
            expire(now);
            return failures == 0 && pending == 0;
        }

        private void expire(Instant now) {
            if (!now.isBefore(expires)) {
                failures = 0;
            }
        }
    }

    LoginThrottle(Clock clock) {
        this.clock = clock;
    }

    synchronized Attempt begin(HttpExchange exchange, String username) {
        Instant now = clock.instant();
        if (!now.isBefore(nextCleanup)) {
            sources.values().removeIf(bucket -> bucket.idle(now));
            accounts.values().removeIf(bucket -> bucket.idle(now));
            nextCleanup = now.plusSeconds(60);
        }
        InetAddress address = exchange.getRemoteAddress().getAddress();
        var key = new AccountSource(address, username);
        var source = sources.computeIfAbsent(address, ignored -> new Bucket());
        long wait = source.retryAfter(now, SOURCE_LIMIT);
        if (wait > 0) {
            reject(exchange, wait);
        }
        var account = accounts.computeIfAbsent(key, ignored -> new Bucket());
        wait = account.retryAfter(now, ACCOUNT_LIMIT);
        if (wait > 0) {
            reject(exchange, wait);
        }
        // Reserve before hashing so concurrent requests share the same limits.
        source.pending++;
        account.pending++;
        return new Attempt(source, account);
    }

    synchronized void finish(Attempt attempt, Result result) {
        var source = attempt.source();
        var account = attempt.account();
        source.pending--;
        account.pending--;
        if (result == Result.FAILED) {
            Instant now = clock.instant();
            source.recordFailure(now);
            account.recordFailure(now);
        } else if (result == Result.SUCCEEDED) {
            account.failures = 0;
        }
    }

    private static void reject(HttpExchange exchange, long seconds) {
        exchange.getResponseHeaders().set("Retry-After", Long.toString(seconds));
        throw new Problem(429, "登录尝试过于频繁，请在 " + seconds + " 秒后重试。");
    }
}

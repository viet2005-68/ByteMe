package org.example.bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import org.example.platform.security.LoginRateLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Micro-benchmark đa luồng so sánh LoginRateLimiter pha 1 (synchronized + HashMap) với bản pha 2
 * (ConcurrentHashMap.compute). Không chạy trong {@code mvn test} mặc định:
 *
 * <pre>./mvnw test -Dtest=RateLimiterBenchmark -Dbench=true -Dsurefire.failIfNoSpecifiedTests=false</pre>
 *
 * Kết quả ghi vào {@code target/bench/rate-limiter.txt}. Mỗi cấu hình chạy 3 lần, lấy trung vị.
 */
@EnabledIfSystemProperty(named = "bench", matches = "true")
class RateLimiterBenchmark {
    private interface Limiter { void ip(String ip); void email(String email); }

    private static final int KEYS = 10_000;
    private static final long WARMUP_MS = 1_000, MEASURE_MS = 2_000;
    private static final int ROUNDS = 3;
    private static final String[] IPS = new String[KEYS], EMAILS = new String[KEYS];
    static {
        for (int i = 0; i < KEYS; i++) { IPS[i] = "10.0." + (i / 256) + "." + (i % 256); EMAILS[i] = "user" + i + "@byteme.test"; }
    }

    private static final class SettableClock extends Clock {
        volatile Instant now = Instant.parse("2026-12-01T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static Limiter phase1(Clock clock) {
        var l = new Phase1LoginRateLimiter(clock, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 1, 900);
        return new Limiter() { public void ip(String ip) { l.ip(ip); } public void email(String e) { l.email(e); } };
    }

    private static Limiter phase2(Clock clock) {
        var l = new LoginRateLimiter(clock, Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 1, 900);
        return new Limiter() { public void ip(String ip) { l.ip(ip); } public void email(String e) { l.email(e); } };
    }

    /** Một lượt login = 1 lần ip() ở filter + 1 lần email() ở controller, key ngẫu nhiên trong 10.000 user. */
    private static double throughput(Limiter limiter, int threads) throws Exception {
        var ops = new LongAdder();
        var measuring = new AtomicBoolean(false);
        var stop = new AtomicBoolean(false);
        var ready = new CountDownLatch(threads);
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            workers.add(Thread.ofPlatform().start(() -> {
                var rnd = ThreadLocalRandom.current();
                ready.countDown();
                while (!stop.get()) {
                    int k = rnd.nextInt(KEYS);
                    limiter.ip(IPS[k]);
                    limiter.email(EMAILS[k]);
                    if (measuring.get()) ops.increment();
                }
            }));
        }
        ready.await();
        Thread.sleep(WARMUP_MS);
        measuring.set(true);
        long start = System.nanoTime();
        Thread.sleep(MEASURE_MS);
        long elapsed = System.nanoTime() - start;
        stop.set(true);
        for (var w : workers) w.join();
        return ops.sum() * 1e9 / elapsed;
    }

    /**
     * Độ trễ lớn nhất mà các luồng login khác thấy trong lúc một luồng dọn 100.000 bucket hết hạn.
     * Pha 1 dọn trong khóa toàn cục nên mọi luồng phải chờ hết lượt quét.
     */
    private static double cleanupStallMicros(java.util.function.Function<Clock, Limiter> factory, int threads) throws Exception {
        var clock = new SettableClock();
        var limiter = factory.apply(clock);
        for (int i = 0; i < 100_000 - KEYS * 2; i++) limiter.ip("stale-" + i);
        for (int k = 0; k < KEYS; k++) { limiter.ip(IPS[k]); limiter.email(EMAILS[k]); }
        // Mọi bucket hết hạn: lượt gọi đầu tiên kích hoạt dọn rác.
        clock.now = clock.now.plusSeconds(901);
        var go = new CountDownLatch(1);
        var ready = new CountDownLatch(threads);
        long[] worst = new long[threads];
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int id = t;
            workers.add(Thread.ofPlatform().start(() -> {
                var rnd = ThreadLocalRandom.current();
                ready.countDown();
                try { go.await(); } catch (InterruptedException e) { return; }
                for (int i = 0; i < 2_000; i++) {
                    int k = rnd.nextInt(KEYS);
                    long s = System.nanoTime();
                    limiter.email(EMAILS[k]);
                    worst[id] = Math.max(worst[id], System.nanoTime() - s);
                }
            }));
        }
        ready.await();
        go.countDown();
        for (var w : workers) w.join();
        // Bỏ luồng chịu lượt dọn (độ trễ lớn nhất), lấy luồng chờ lâu nhất trong số còn lại.
        Arrays.sort(worst);
        return worst[threads - 2] / 1_000.0;
    }

    private static double median(double[] v) { var c = v.clone(); Arrays.sort(c); return c[c.length / 2]; }

    @Test void compare() throws Exception {
        var out = new StringBuilder();
        int cpus = Runtime.getRuntime().availableProcessors();
        out.append("# RateLimiterBenchmark — ").append(Instant.now()).append('\n')
           .append("JVM ").append(Runtime.version()).append(", ").append(cpus).append(" CPU\n")
           .append("Một lượt = ip() + email(), 10.000 user ngẫu nhiên; ").append(ROUNDS)
           .append(" lần × ").append(MEASURE_MS).append(" ms, lấy trung vị.\n\n")
           .append("## Throughput (lượt login/giây qua rate limiter)\n\n")
           .append("| Luồng | Pha 1 synchronized | Pha 2 ConcurrentHashMap | Tỉ lệ |\n| --- | --- | --- | --- |\n");
        for (int threads : new int[]{1, 2, 4, 8, 16, 32}) {
            double[] before = new double[ROUNDS], after = new double[ROUNDS];
            for (int r = 0; r < ROUNDS; r++) {
                before[r] = throughput(phase1(Clock.systemUTC()), threads);
                after[r] = throughput(phase2(Clock.systemUTC()), threads);
            }
            double b = median(before), a = median(after);
            out.append(String.format("| %d | %,.0f | %,.0f | ×%.1f |%n", threads, b, a, a / b));
        }
        out.append("\n## Độ trễ lớn nhất của luồng khác khi một luồng dọn 100.000 bucket (µs)\n\n")
           .append("| Luồng | Pha 1 | Pha 2 |\n| --- | --- | --- |\n");
        for (int threads : new int[]{4, 16}) {
            double[] before = new double[ROUNDS], after = new double[ROUNDS];
            for (int r = 0; r < ROUNDS; r++) {
                before[r] = cleanupStallMicros(RateLimiterBenchmark::phase1, threads);
                after[r] = cleanupStallMicros(RateLimiterBenchmark::phase2, threads);
            }
            out.append(String.format("| %d | %,.0f | %,.0f |%n", threads, median(before), median(after)));
        }
        System.out.println(out);
        Path file = Path.of("target", "bench", "rate-limiter.txt");
        Files.createDirectories(file.getParent());
        Files.writeString(file, out);
    }
}

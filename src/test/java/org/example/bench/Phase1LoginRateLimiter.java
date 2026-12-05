package org.example.bench;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;

/** Bản sao nguyên văn LoginRateLimiter pha 1 (tag phase1-final), chỉ dùng làm mốc "trước" cho benchmark. */
final class Phase1LoginRateLimiter {
    static final class LimitExceeded extends RuntimeException {
        private final long retry; LimitExceeded(long retry) { super("LOGIN_RATE_LIMITED");this.retry=retry; }
        long retryAfter() { return retry; }
    }
    private record Bucket(long start,int count) {}
    private final Map<String,Bucket> buckets=new HashMap<>();
    private final Clock clock;private final int emailLimit,ipLimit;private final long window;
    private long nextCleanup;
    Phase1LoginRateLimiter(Clock clock,int emailLimit,int ipLimit,long window) {
        if(emailLimit<=0 || ipLimit<=0 || window<=0) throw new IllegalArgumentException("Quota phải dương");
        this.clock=clock;this.emailLimit=emailLimit;this.ipLimit=ipLimit;this.window=window;
    }
    void email(String email) { take("email:"+email,emailLimit); }
    void ip(String ip) { take("ip:"+ip,ipLimit); }
    private synchronized void take(String key,int limit) {
        long now=clock.instant().getEpochSecond();
        if(now>=nextCleanup) { buckets.entrySet().removeIf(e->now>=e.getValue().start()+window);nextCleanup=now+window; }
        Bucket old=buckets.get(key);
        if(old!=null && now>=old.start()+window) old=null;
        if(old!=null && old.count()>=limit) throw new LimitExceeded(Math.max(1,old.start()+window-now));
        if(old==null && buckets.size()>=100000) throw new LimitExceeded(window);
        buckets.put(key,old==null?new Bucket(now,1):new Bucket(old.start(),old.count()+1));
    }
}

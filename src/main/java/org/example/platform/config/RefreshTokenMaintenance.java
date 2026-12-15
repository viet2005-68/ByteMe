package org.example.platform.config;

import org.example.service.RefreshTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Định kỳ xóa refresh token đã hết hạn để bảng không phình theo số lần đăng nhập. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class RefreshTokenMaintenance {
    private static final Logger log = LoggerFactory.getLogger(RefreshTokenMaintenance.class);
    private static final int BATCH = 1000;
    private final RefreshTokenService sessions;

    RefreshTokenMaintenance(RefreshTokenService sessions) {
        this.sessions = sessions;
    }

    @Scheduled(initialDelayString = "${auth.refresh.cleanup-interval:PT1H}", fixedDelayString = "${auth.refresh.cleanup-interval:PT1H}")
    void purge() {
        try {
            // Xóa theo lô nhỏ để không giữ khóa lâu; tối đa 10 lô mỗi lượt.
            for (int i = 0; i < 10 && sessions.purgeExpired(BATCH) == BATCH; i++) { }
        } catch (RuntimeException e) {
            log.warn("Không dọn được refresh token hết hạn: {}", e.toString());
        }
    }
}

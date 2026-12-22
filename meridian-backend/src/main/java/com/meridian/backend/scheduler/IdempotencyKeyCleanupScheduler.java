package com.meridian.backend.scheduler;

import com.meridian.backend.service.IdempotencyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// A repeat arrives within seconds or minutes, so a day-old key has done its job.
@ConditionalOnProperty(prefix = "meridian.scheduling", name = "enabled", havingValue = "true", matchIfMissing = true)
@Component
public class IdempotencyKeyCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyCleanupScheduler.class);

    private final IdempotencyService idempotency;

    public IdempotencyKeyCleanupScheduler(IdempotencyService idempotency) {
        this.idempotency = idempotency;
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 180_000)
    public void forgetOldKeys() {
        try {
            int removed = idempotency.forgetOld();
            if (removed > 0) log.info("Removed {} old idempotency keys", removed);
        } catch (Exception e) {
            log.warn("Idempotency-key cleanup failed", e);
        }
    }
}

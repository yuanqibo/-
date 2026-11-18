package team.acg.access.assets.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Component
public class AuditLogRetentionScheduler {
    private static final Logger log = LoggerFactory.getLogger(AuditLogRetentionScheduler.class);

    private final AuditLogRepository repository;
    private final int retentionDays;

    public AuditLogRetentionScheduler(AuditLogRepository repository,
                                      @Value("${asset-portal.audit-log.retention-days:30}") int retentionDays) {
        this.repository = repository;
        this.retentionDays = Math.max(1, retentionDays);
    }

    @EventListener(ApplicationReadyEvent.class)
    void purgeOnStartup() {
        purge();
    }

    @Scheduled(cron = "${asset-portal.audit-log.retention-cron:0 15 3 * * *}")
    void purgeDaily() {
        purge();
    }

    void purge() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(retentionDays));
        try {
            int deleted = repository.deleteOlderThan(cutoff);
            if (deleted > 0) {
                log.info("Purged {} audit log rows older than {}", deleted, cutoff);
            }
        } catch (RuntimeException error) {
            log.warn("Audit log retention purge failed: {}", error.getMessage());
        }
    }
}

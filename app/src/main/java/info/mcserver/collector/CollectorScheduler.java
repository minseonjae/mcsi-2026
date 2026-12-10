package info.mcserver.collector;

import static info.mcserver.support.DbTime.toDb;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;

/**
 * 주기 실행만 담당. 테스트에서는 mcsi.collector.enabled=false 로 꺼 두고 CollectorService 를 직접 부른다.
 */
@Component
@ConditionalOnProperty(name = "mcsi.collector.enabled", havingValue = "true", matchIfMissing = true)
public class CollectorScheduler {

    private static final Logger log = LoggerFactory.getLogger(CollectorScheduler.class);
    private static final int DELETE_CHUNK = 10_000;

    private final CollectorService collector;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final McsiProperties props;
    private final AtomicBoolean running = new AtomicBoolean();

    public CollectorScheduler(CollectorService collector, JdbcClient jdbc, Clock clock, McsiProperties props) {
        this.collector = collector;
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
    }

    /**
     * interval 마다 시작 (회차 소요 시간만큼 주기가 밀리지 않도록 fixedRate).
     * 가상 스레드 스케줄러는 회차마다 새 스레드를 쓰므로, 이전 회차가 아직 돌고 있으면 이번 회차는 건너뛴다.
     */
    @Scheduled(initialDelayString = "PT10S", fixedRateString = "${mcsi.collector.interval}")
    public void collect() {
        if (!running.compareAndSet(false, true)) {
            log.warn("previous collect round still running, skipping this one");
            return;
        }
        try {
            collector.collectOnce();
        } catch (RuntimeException e) {
            // 한 회차 실패(DB 일시 장애 등)로 스케줄이 멈추지 않도록
            log.error("collect round failed", e);
        } finally {
            running.set(false);
        }
    }

    /** 매일 새벽, 보관 기간이 지난 snapshots·시간별 요약·버전/MOTD 기록 정리 (daily_stats 는 남김) */
    @Scheduled(cron = "0 30 4 * * *", zone = "${mcsi.zone}")
    public void purgeOldSnapshots() {
        var cutoff = toDb(clock.instant().minus(props.collector().snapshotRetention()));
        int total = deleteInChunks("DELETE FROM snapshots WHERE checked_at < :cutoff", cutoff);
        log.info("purged {} snapshots older than {}", total, cutoff);

        var historyCutoff = toDb(clock.instant().minus(props.collector().historyRetention()));
        int hourly = deleteInChunks("DELETE FROM hourly_stats WHERE hour_at < :cutoff", historyCutoff);
        int values = deleteInChunks("DELETE FROM server_history WHERE last_seen < :cutoff", historyCutoff);
        log.info("purged {} hourly stats and {} history values older than {}", hourly, values, historyCutoff);
    }

    /** 큰 트랜잭션 하나로 지우지 않도록 DELETE_CHUNK 줄씩 나눠 지운다 */
    private int deleteInChunks(String delete, LocalDateTime cutoff) {
        int total = 0;
        int deleted;
        do {
            deleted = jdbc.sql(delete + " LIMIT " + DELETE_CHUNK)
                    .param("cutoff", cutoff)
                    .update();
            total += deleted;
        } while (deleted == DELETE_CHUNK);
        return total;
    }
}

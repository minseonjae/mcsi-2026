package info.mcserver.collector;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import info.mcserver.McsiProperties;
import info.mcserver.net.InternetCheck;
import info.mcserver.ping.MinecraftPinger;
import info.mcserver.ping.PingResult;
import info.mcserver.server.ServerRepository;
import info.mcserver.server.ServerRepository.ServerTarget;

/**
 * 등록된 모든 서버를 한 번 확인하고 결과를 저장한다.
 * 서버마다 가상 스레드 하나를 쓰고, 동시에 확인하는 수는 Semaphore 로 제한한다.
 *
 * <p>우리 쪽 인터넷이 끊기면 모든 서버가 응답하지 않는 것으로 보인다. 그대로 저장하면 멀쩡한 서버들에 장애 기록이 남고
 * 주인에게 알림도 가므로, 그런 회차는 저장하지 않고 넘긴다. 기록이 비어 있는 것만으로는 장애가 되지 않는다.
 */
@Service
public class CollectorService {

    private static final Logger log = LoggerFactory.getLogger(CollectorService.class);

    private final ServerRepository servers;
    private final MinecraftPinger pinger;
    private final InternetCheck internet;
    private final StatsWriter writer;
    private final Clock clock;
    private final McsiProperties.Collector props;
    private final ApplicationEventPublisher events;

    public CollectorService(ServerRepository servers, MinecraftPinger pinger, InternetCheck internet,
                            StatsWriter writer, Clock clock, McsiProperties props, ApplicationEventPublisher events) {
        this.events = events;
        this.servers = servers;
        this.pinger = pinger;
        this.internet = internet;
        this.writer = writer;
        this.clock = clock;
        this.props = props.collector();
    }

    /** 저장한 회차의 요약. 우리 쪽 인터넷이 끊긴 것으로 보여 저장하지 않았으면 비어 있다 */
    public Optional<RoundSummary> collectOnce() {
        Instant checkedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        long started = System.nanoTime();

        // 서버들을 확인하는 바로 그때의 인터넷 상태를 봐야 하므로 동시에 확인한다
        var internetWorks = CompletableFuture.supplyAsync(internet::works, Thread::startVirtualThread);
        List<Collected> results = pingAll(servers.findCollectTargets());
        if (!internetWorks.join()) {
            long online = results.stream().filter(c -> c.result().online() && !c.server().banned()).count();
            int usual = servers.usualOnlineCount();
            if (usual > 0 && online * 2 <= usual) {
                log.warn("our own internet looks down: {} servers online, usually {}. round not saved", online, usual);
                return Optional.empty();
            }
            log.warn("internet check failed but {} servers are online (usually {}), round saved", online, usual);
        }
        StatsWriter.Totals totals = writer.save(checkedAt, results); // 전체 합계는 저장한 값 그대로 (밴 서버 제외)

        var summary = new RoundSummary(
                checkedAt,
                results.size(),
                totals.onlineServers(),
                totals.totalPlayers(),
                Duration.ofNanos(System.nanoTime() - started));
        log.info("collect round: {} servers, {} online, {} players, took {} ms",
                summary.servers(), summary.onlineServers(), summary.totalPlayers(), summary.took().toMillis());
        events.publishEvent(summary); // 저장(커밋)이 끝난 뒤라 화면 캐시가 새 값을 읽을 수 있다
        return Optional.of(summary);
    }

    private List<Collected> pingAll(List<ServerTarget> targets) {
        var limit = new Semaphore(Math.max(1, props.concurrency()));
        // 핑 자체에 시간 제한이 있지만, DNS 조회 등 예상 밖의 지연에 대비한 최종 안전장치
        long hardLimitMs = props.timeout().multipliedBy(5).toMillis();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<PingResult>> futures = new ArrayList<>(targets.size());
            for (ServerTarget t : targets) {
                futures.add(executor.submit(() -> {
                    limit.acquire();
                    try {
                        return pinger.ping(t.host(), t.port());
                    } finally {
                        limit.release();
                    }
                }));
            }

            List<Collected> results = new ArrayList<>(targets.size());
            for (int i = 0; i < targets.size(); i++) {
                results.add(new Collected(targets.get(i), await(futures.get(i), targets.get(i), hardLimitMs)));
            }
            return results;
        }
    }

    private static PingResult await(Future<PingResult> future, ServerTarget target, long hardLimitMs) {
        try {
            return future.get(hardLimitMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true); // 가상 스레드의 소켓 대기는 interrupt 로 풀린다
            log.warn("ping hard timeout: {} ({}:{})", target.name(), target.host(), target.port());
            return PingResult.offline(false);
        } catch (ExecutionException e) {
            log.warn("ping error: {} ({}:{})", target.name(), target.host(), target.port(), e.getCause());
            return PingResult.offline(false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PingResult.offline(false);
        }
    }

    public record Collected(ServerTarget server, PingResult result) {
    }

    /** onlineServers·totalPlayers 는 global_snapshots 에 넣은 값과 같다 (순위 밴 서버 제외) */
    public record RoundSummary(Instant checkedAt, int servers, int onlineServers, int totalPlayers, Duration took) {
    }
}

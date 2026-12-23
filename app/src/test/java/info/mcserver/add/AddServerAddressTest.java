package info.mcserver.add;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import info.mcserver.McsiProperties;
import info.mcserver.add.AddServerService.Rejected;
import info.mcserver.net.AddressPolicy;
import info.mcserver.ping.SrvResolver;

/** 서버 주소가 가리키는 IP 검사 (KISA 조회 횟수 상한, 같은 서버 비교 키) */
class AddServerAddressTest {

    private final AtomicInteger lookups = new AtomicInteger();
    private final AddServerService service = new AddServerService(
            new McsiProperties(ZoneId.of("Asia/Seoul"), null, null, null,
                    new McsiProperties.Add(true, "s", "s", "k", 5, Duration.ofMinutes(10)), null, null, null, false),
            new AttemptLimiter(Clock.systemUTC(), 5, Duration.ofMinutes(10)),
            (token, ip) -> true,
            address -> {
                lookups.incrementAndGet();
                return "KR";
            },
            AddressPolicy.publicOnly(), null, null, null, null, Clock.systemUTC());

    @Test
    void tooManyAddressesAreRejectedBeforeAnyCountryLookup() {
        assertThatThrownBy(() -> service.checkAddresses(publicAddresses(AddServerService.MAX_ADDRESSES + 1)))
                .isInstanceOf(Rejected.class)
                .hasMessageContaining("너무 많은 IP");
        assertThat(lookups).hasValue(0);
    }

    @Test
    void upToTheLimitEveryAddressIsChecked() throws Rejected {
        service.checkAddresses(publicAddresses(AddServerService.MAX_ADDRESSES));
        assertThat(lookups).hasValue(AddServerService.MAX_ADDRESSES);
    }

    @Test
    void endpointKeysIncludeThePort() {
        var a = List.of(InetAddress.ofLiteral("211.234.10.1"), InetAddress.ofLiteral("211.234.10.2"));
        assertThat(AddServerService.endpoints(a, 25565)).containsExactly("211.234.10.1|25565", "211.234.10.2|25565");
        assertThat(AddServerService.endpoints(a, 25566)).doesNotContainAnyElementsOf(AddServerService.endpoints(a, 25565));
    }

    @Test
    void existingServerAddressesAreCachedBetweenAttempts() throws Rejected {
        AtomicInteger srvLookups = new AtomicInteger();
        SrvResolver srv = host -> {
            srvLookups.incrementAndGet();
            return Optional.of(new SrvResolver.Target("211.234.10.9", 25565));
        };
        var withSrv = new AddServerService(
                new McsiProperties(ZoneId.of("Asia/Seoul"), null, null, null,
                        new McsiProperties.Add(true, "s", "s", "k", 5, Duration.ofMinutes(10)), null, null, null, false),
                new AttemptLimiter(Clock.systemUTC(), 5, Duration.ofMinutes(10)), (token, ip) -> true,
                address -> "KR", AddressPolicy.publicOnly(), srv, null, null, null, Clock.systemUTC());
        var rows = IntStream.rangeClosed(1, 20)
                .mapToObj(i -> new AddServerService.Existing("서버" + i, "play" + i + ".example.kr", 25565))
                .toList();

        assertThat(withSrv.sameServer(Set.of("1.1.1.1|25565"), rows)).isNull();
        assertThat(srvLookups).hasValue(20);

        // 두 번째 시도부터는 다시 조회하지 않는다
        assertThat(withSrv.sameServer(Set.of("211.234.10.9|25565"), rows)).isEqualTo("서버1");
        assertThat(withSrv.sameServer(Set.of("1.1.1.1|25565"), rows)).isNull();
        assertThat(srvLookups).hasValue(20);
    }

    private static List<InetAddress> publicAddresses(int n) {
        return IntStream.rangeClosed(1, n).mapToObj(i -> InetAddress.ofLiteral("211.234.10." + i)).toList();
    }
}

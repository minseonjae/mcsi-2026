package info.mcserver.ping;

import java.util.Optional;

/** {@code _minecraft._tcp.<host>} SRV 레코드 조회. 테스트에서 가짜로 바꿔 끼울 수 있게 인터페이스로 둔다. */
public interface SrvResolver {

    Optional<Target> resolve(String host);

    record Target(String host, int port) {
    }
}

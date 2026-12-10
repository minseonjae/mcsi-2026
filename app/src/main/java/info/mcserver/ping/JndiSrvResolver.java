package info.mcserver.ping;

import java.time.Duration;
import java.util.Hashtable;
import java.util.Optional;

import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** JDK 내장 DNS 클라이언트(JNDI)로 SRV 를 조회한다. 외부 라이브러리 불필요. */
public class JndiSrvResolver implements SrvResolver {

    private static final Logger log = LoggerFactory.getLogger(JndiSrvResolver.class);

    private final Duration timeout;

    public JndiSrvResolver(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public Optional<Target> resolve(String host) {
        var env = new Hashtable<String, String>();
        env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", String.valueOf(timeout.toMillis()));
        env.put("com.sun.jndi.dns.timeout.retries", "1");

        InitialDirContext ctx = null;
        try {
            ctx = new InitialDirContext(env);
            Attribute srv = ctx.getAttributes("_minecraft._tcp." + host, new String[] {"SRV"}).get("SRV");
            if (srv == null || srv.size() == 0) {
                return Optional.empty();
            }
            // 형식: "우선순위 가중치 포트 대상."  (여러 개면 첫 번째 사용, 마인크래프트 클라이언트와 동일)
            String[] parts = srv.get(0).toString().trim().split("\\s+");
            if (parts.length < 4) {
                return Optional.empty();
            }
            int port = Integer.parseInt(parts[2]);
            String target = parts[3].endsWith(".") ? parts[3].substring(0, parts[3].length() - 1) : parts[3];
            return target.isEmpty() ? Optional.empty() : Optional.of(new Target(target, port));
        } catch (NamingException | NumberFormatException e) {
            // 레코드가 없는 경우(NameNotFound)가 대부분이라 debug 로만 남김
            log.debug("SRV lookup failed for {}: {}", host, e.toString());
            return Optional.empty();
        } finally {
            if (ctx != null) {
                try {
                    ctx.close();
                } catch (NamingException ignored) {
                    // 닫기 실패는 무시
                }
            }
        }
    }
}

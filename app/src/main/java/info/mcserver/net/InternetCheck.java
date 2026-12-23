package info.mcserver.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 우리 쪽 인터넷이 되는지 확인한다. 서버들이 한꺼번에 응답하지 않을 때, 서버가 꺼진 것인지
 * 우리 쪽이 끊긴 것인지 가리는 데 쓴다 (CollectorService).
 *
 * <p>널리 쓰이는 사이트 몇 곳에 접속만 해 보고 바로 끊는다. 절반 넘게 접속되면 정상으로 본다 (한 곳이 멈춰도 판단이 바뀌지 않게).
 * IP 가 아니라 이름으로 접속하므로 DNS 가 안 되는 것도 끊긴 것으로 본다. 등록된 서버도 거의 다 도메인 주소라 그때는 같이 실패한다.
 */
public class InternetCheck {

    private final List<String> sites;
    private final Duration timeout;

    /** @param sites "주소:포트" 목록 (형식은 McsiProperties 가 검사). 비어 있으면 확인하지 않고 늘 정상으로 본다 */
    public InternetCheck(List<String> sites, Duration timeout) {
        this.sites = List.copyOf(sites);
        this.timeout = timeout;
    }

    /** timeout 안에 이름 찾기와 접속이 모두 끝난 곳만 센다. 이름 찾기가 오래 걸려도 timeout 이 지나면 기다리지 않는다 */
    public boolean works() {
        if (sites.isEmpty()) {
            return true;
        }
        List<Callable<Boolean>> tries = new ArrayList<>();
        sites.forEach(site -> tries.add(() -> connects(site)));
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            long connected = executor.invokeAll(tries, timeout.toMillis(), TimeUnit.MILLISECONDS).stream()
                    .filter(t -> t.state() == Future.State.SUCCESS && t.resultNow()).count();
            return connected * 2 > sites.size();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            executor.shutdownNow();
        }
    }

    private boolean connects(String site) {
        int colon = site.lastIndexOf(':');
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(site.substring(0, colon), Integer.parseInt(site.substring(colon + 1))),
                    (int) timeout.toMillis());
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}

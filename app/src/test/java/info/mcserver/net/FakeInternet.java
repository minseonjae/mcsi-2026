package info.mcserver.net;

import java.time.Duration;
import java.util.List;

/** 테스트용: 우리 쪽 인터넷을 끊고 잇는다 */
public class FakeInternet extends InternetCheck {

    private volatile boolean up = true;
    private volatile long askedAt;

    public FakeInternet() {
        super(List.of(), Duration.ZERO);
    }

    public void set(boolean up) {
        this.up = up;
    }

    /** 마지막으로 확인한 때 (System.nanoTime) */
    public long askedAt() {
        return askedAt;
    }

    @Override
    public boolean works() {
        askedAt = System.nanoTime();
        return up;
    }
}

package info.mcserver.ping;

import java.io.FilterInputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;

/**
 * 소켓 읽기마다 남은 시간만큼만 기다리게 하는 스트림.
 * 1바이트씩 천천히 보내는 서버도 전체 마감 시간 안에 끊는다 (SO_TIMEOUT 만으로는 바이트마다 시간이 새로 시작됨).
 */
final class DeadlineInputStream extends FilterInputStream {

    private final Socket socket;
    private final long deadlineNanos;
    private final long maxWaitMs;

    /** @param maxWaitMs 읽기 한 번에 기다리는 최대 시간 (원래 SO_TIMEOUT 과 같은 값) */
    DeadlineInputStream(Socket socket, long deadlineNanos, long maxWaitMs) throws IOException {
        super(socket.getInputStream());
        this.socket = socket;
        this.deadlineNanos = deadlineNanos;
        this.maxWaitMs = maxWaitMs;
    }

    @Override
    public int read() throws IOException {
        limitWait();
        try {
            return super.read();
        } catch (SocketTimeoutException e) {
            throw timedOut(e);
        }
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        limitWait();
        try {
            return super.read(b, off, len);
        } catch (SocketTimeoutException e) {
            throw timedOut(e);
        }
    }

    /** 전체 마감 시간 때문에 끊긴 것이면 TooSlowException, 아니면 원래 예외 */
    private IOException timedOut(SocketTimeoutException e) {
        return System.nanoTime() - deadlineNanos >= 0 ? new TooSlowException() : e;
    }

    private void limitWait() throws IOException {
        long remainingMs = (deadlineNanos - System.nanoTime() + 999_999) / 1_000_000; // 올림
        if (remainingMs <= 0) {
            throw new TooSlowException();
        }
        // 0 은 "무한 대기"라서 최소 1ms
        socket.setSoTimeout((int) Math.max(1, Math.min(Math.min(remainingMs, maxWaitMs), Integer.MAX_VALUE)));
    }

    /** 전체 마감 시간 초과 */
    static final class TooSlowException extends IOException {
        TooSlowException() {
            super("response too slow");
        }
    }
}

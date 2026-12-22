package info.mcserver.owner;

/** 사용자에게 그대로 보여줄 거절 사유 (서버 주인 인증, 소개 저장, 배너 올리기) */
public final class Rejected extends Exception {

    public Rejected(String message) {
        super(message);
    }
}

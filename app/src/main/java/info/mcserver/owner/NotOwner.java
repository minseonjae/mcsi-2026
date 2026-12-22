package info.mcserver.owner;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** 없는 서버이거나 이 회원이 주인이 아님. 남의 서버가 있는지도 알 수 없게 둘 다 404 */
@ResponseStatus(HttpStatus.NOT_FOUND)
public final class NotOwner extends RuntimeException {

    public NotOwner() {
        super("not found", null, false, false);
    }
}

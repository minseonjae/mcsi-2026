package info.mcserver.add;

import java.net.InetAddress;

/** IP 주소가 등록된 국가 (ISO 2글자, 예: KR) */
public interface CountryLookup {

    /** @throws LookupFailedException 조회 서비스가 응답하지 않을 때 */
    String country(InetAddress address) throws LookupFailedException;

    final class LookupFailedException extends Exception {
        public LookupFailedException(String message) {
            super(message);
        }
    }
}

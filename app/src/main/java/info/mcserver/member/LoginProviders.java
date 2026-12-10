package info.mcserver.member;

import java.util.List;

import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.stereotype.Component;

import info.mcserver.McsiProperties;

/**
 * 구글 로그인 설정. .env 에 키가 있을 때만 켠다 (없으면 로그인 화면에 "준비 중").
 * openid 범위만 요청해서 계정 고유번호(sub)만 받는다. 이름·이메일·사진은 요청하지 않는다.
 */
@Component
public class LoginProviders {

    public static final String GOOGLE = "google";

    private final List<ClientRegistration> registrations;
    private final ClientRegistrationRepository repository;

    public LoginProviders(McsiProperties props) {
        var login = props.login();
        if (login != null && configured(login.googleClientId(), login.googleClientSecret())) {
            this.registrations = List.of(CommonOAuth2Provider.GOOGLE.getBuilder(GOOGLE)
                    .clientId(login.googleClientId())
                    .clientSecret(login.googleClientSecret())
                    .scope("openid")
                    .build());
        } else {
            this.registrations = List.of();
        }
        this.repository = registrations.isEmpty() ? null : new InMemoryClientRegistrationRepository(registrations);
    }

    public boolean enabled() {
        return !registrations.isEmpty();
    }

    /** enabled() 일 때만 쓴다 */
    public ClientRegistrationRepository repository() {
        return repository;
    }

    /** 로그인 화면 버튼용 */
    public List<String> ids() {
        return registrations.stream().map(ClientRegistration::getRegistrationId).toList();
    }

    public static String label(String provider) {
        return switch (provider) {
            case GOOGLE -> "Google";
            default -> provider;
        };
    }

    private static boolean configured(String id, String secret) {
        return id != null && !id.isBlank() && secret != null && !secret.isBlank();
    }
}

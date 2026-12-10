package info.mcserver.member;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * 로그인한 회원. 세션에는 이것만 남기고, 로그인 서비스가 준 원본 정보(ID 토큰 등)는 버린다.
 * 구글 로그인(OpenID Connect)의 결과로 쓰이므로 OidcUser 형태를 갖췄지만 토큰·클레임은 비어 있다.
 *
 * @param provider 이번에 로그인한 서비스 (google)
 */
public record Member(long id, String nickname, String provider) implements OidcUser, Serializable {

    @Override
    public Map<String, Object> getAttributes() {
        return Map.of();
    }

    @Override
    public Map<String, Object> getClaims() {
        return Map.of();
    }

    @Override
    public OidcUserInfo getUserInfo() {
        return null;
    }

    @Override
    public OidcIdToken getIdToken() {
        return null;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_USER"));
    }

    @Override
    public String getName() {
        return Long.toString(id);
    }

    public String providerLabel() {
        return LoginProviders.label(provider);
    }
}

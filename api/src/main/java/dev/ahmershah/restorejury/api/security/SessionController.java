package dev.ahmershah.restorejury.api.security;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SessionController {

	private final OidcAccess oidc;

	public SessionController(OidcAccess oidc) {
		this.oidc = oidc;
	}

	@GetMapping("/session")
	public ResponseEntity<Session> session(Authentication authentication, CsrfToken csrf) {
		if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
			return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(new Session(this.oidc.enabled(), false, null, null, null, null));
		}
		var roles = authentication.getAuthorities().stream().map(authority -> authority.getAuthority()).toList();
		String role = roles.contains("ROLE_OPERATOR") ? "operator" : roles.contains("ROLE_VIEWER") ? "viewer" : null;
		String name = user.getPreferredUsername() == null ? user.getSubject() : user.getPreferredUsername();
		return ResponseEntity.ok()
			.cacheControl(CacheControl.noStore())
			.body(new Session(true, true, name, role, csrf.getToken(), csrf.getHeaderName()));
	}

	public record Session(boolean oidcEnabled, boolean authenticated, String name, String role, String csrfToken,
			String csrfHeader) {
	}

}

package dev.ahmershah.restorejury.api.security;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.web.csrf.DefaultCsrfToken;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OidcAccessTests {

	private static final String ISSUER = "https://fixture.invalid";

	@Test
	void demandsOpenidIssuerAndDistinctNonemptyGroups() {
		assertFalse(access(null, "groups", "viewer", "operator").enabled());
		assertTrue(access(registration(Set.of("openid"), ISSUER), "groups", "viewer", "operator").enabled());
		assertThrows(IllegalArgumentException.class,
				() -> access(registration(Set.of("profile"), ISSUER), "groups", "viewer", "operator"));
		assertThrows(IllegalArgumentException.class,
				() -> access(registration(Set.of("openid"), null), "groups", "viewer", "operator"));
		var registration = registration(Set.of("openid"), ISSUER);
		assertThrows(IllegalArgumentException.class, () -> access(registration, "", "viewer", "operator"));
		assertThrows(IllegalArgumentException.class, () -> access(registration, "groups", "", "operator"));
		assertThrows(IllegalArgumentException.class, () -> access(registration, "groups", "viewer", ""));
		assertThrows(IllegalArgumentException.class, () -> access(registration, "groups", "viewer", "viewer"));
	}

	@Test
	void grantsRolesOnlyForExpectedIssuerAndListClaims() {
		var access = access(registration(Set.of("openid"), ISSUER), "groups", "viewer", "operator");
		var viewer = new SimpleGrantedAuthority("ROLE_VIEWER");
		var operator = new SimpleGrantedAuthority("ROLE_OPERATOR");
		var scope = new SimpleGrantedAuthority("SCOPE_openid");
		var valid = new OidcUserAuthority(token(ISSUER, List.of("viewer", "operator")));
		assertTrue(access.roles().mapAuthorities(List.of(valid, scope)).containsAll(List.of(viewer, operator, scope)));
		for (var invalid : List.of(new OidcUserAuthority(token("https://other.invalid", List.of("operator"))),
				new OidcUserAuthority(token(ISSUER, "operator")),
				new OidcUserAuthority(token(ISSUER, List.of("other"))))) {
			var authorities = access.roles().mapAuthorities(List.of(invalid, operator));
			assertFalse(authorities.contains(operator));
			assertFalse(authorities.contains(viewer));
		}
	}

	@Test
	void exposesOnlyTrustedSessionRolesAndFallsBackToSubject() {
		var controller = new SessionController(
				access(registration(Set.of("openid"), ISSUER), "groups", "viewer", "operator"));
		assertFalse(controller.session(null, null).getBody().authenticated());
		assertFalse(controller.session(UsernamePasswordAuthenticationToken.unauthenticated("fixture", ""), null)
			.getBody()
			.authenticated());
		var csrf = new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "fixture-csrf");
		var token = token(ISSUER, List.of());
		var authorities = List.of(new SimpleGrantedAuthority("OIDC_USER"));
		var user = new DefaultOidcUser(authorities, token);
		var auth = UsernamePasswordAuthenticationToken.authenticated(user, "", authorities);
		var session = controller.session(auth, csrf).getBody();
		assertTrue(session.authenticated());
		assertEquals("fixture-subject", session.name());
		assertNull(session.role());
		assertEquals("fixture-csrf", session.csrfToken());
		var now = Instant.now();
		var named = new DefaultOidcUser(authorities, new OidcIdToken("fixture", now, now.plusSeconds(60),
				Map.of("iss", ISSUER, "sub", "fixture-subject", "preferred_username", "fixture-name")));
		assertEquals("fixture-name",
				controller.session(UsernamePasswordAuthenticationToken.authenticated(named, "", authorities), csrf)
					.getBody()
					.name());
	}

	@Test
	void rejectsWeakOrSharedApiCredentials() {
		var configuration = new SecurityConfiguration();
		assertThrows(IllegalArgumentException.class, () -> configuration.ingestion(null, "short"));
		assertThrows(IllegalArgumentException.class, () -> configuration.readers(null, "short", "x".repeat(32), null));
		assertThrows(IllegalArgumentException.class,
				() -> configuration.readers(null, "x".repeat(32), "x".repeat(32), null));
	}

	private static ClientRegistration registration(Set<String> scopes, String issuer) {
		var registration = mock(ClientRegistration.class, RETURNS_DEEP_STUBS);
		when(registration.getScopes()).thenReturn(scopes);
		when(registration.getProviderDetails().getIssuerUri()).thenReturn(issuer);
		return registration;
	}

	private static OidcAccess access(ClientRegistration registration, String claim, String viewer, String operator) {
		var beans = new DefaultListableBeanFactory();
		if (registration != null) {
			ClientRegistrationRepository repository = id -> registration;
			beans.registerSingleton("clientRegistrationRepository", repository);
		}
		return new OidcAccess(beans.getBeanProvider(ClientRegistrationRepository.class), claim, viewer, operator);
	}

	private static OidcIdToken token(String issuer, Object groups) {
		var now = Instant.now();
		return new OidcIdToken("fixture", now, now.plusSeconds(60),
				Map.of("iss", issuer, "sub", "fixture-subject", "groups", groups));
	}

}

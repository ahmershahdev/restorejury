package dev.ahmershah.restorejury.api.security;

import java.util.HashSet;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.stereotype.Component;

@Component
public class OidcAccess {

	private final ClientRegistration registration;

	private final String groupsClaim;

	private final String viewerGroup;

	private final String operatorGroup;

	public OidcAccess(ObjectProvider<ClientRegistrationRepository> registrations,
			@Value("${restorejury.oidc.groups-claim:groups}") String groupsClaim,
			@Value("${restorejury.oidc.viewer-group:restorejury-viewer}") String viewerGroup,
			@Value("${restorejury.oidc.operator-group:restorejury-operator}") String operatorGroup) {
		var repository = registrations.getIfAvailable();
		this.registration = repository == null ? null : repository.findByRegistrationId("restorejury");
		this.groupsClaim = groupsClaim;
		this.viewerGroup = viewerGroup;
		this.operatorGroup = operatorGroup;
		if (enabled() && (!this.registration.getScopes().contains("openid")
				|| this.registration.getProviderDetails().getIssuerUri() == null || groupsClaim.isBlank()
				|| viewerGroup.isBlank() || operatorGroup.isBlank() || viewerGroup.equals(operatorGroup))) {
			throw new IllegalArgumentException("Configure an OpenID Connect issuer and distinct role groups");
		}
	}

	public boolean enabled() {
		return this.registration != null;
	}

	GrantedAuthoritiesMapper roles() {
		return authorities -> {
			var mapped = new HashSet<GrantedAuthority>();
			for (var authority : authorities) {
				if (!authority.getAuthority().startsWith("ROLE_")) {
					mapped.add(authority);
				}
				if (authority instanceof OidcUserAuthority oidc
						&& this.registration.getProviderDetails()
							.getIssuerUri()
							.equals(oidc.getIdToken().getIssuer().toString())
						&& oidc.getIdToken().getClaims().get(this.groupsClaim) instanceof List<?> groups) {
					if (groups.contains(this.operatorGroup)) {
						mapped.add(new SimpleGrantedAuthority("ROLE_OPERATOR"));
					}
					if (groups.contains(this.viewerGroup)) {
						mapped.add(new SimpleGrantedAuthority("ROLE_VIEWER"));
					}
				}
			}
			return mapped;
		};
	}

}

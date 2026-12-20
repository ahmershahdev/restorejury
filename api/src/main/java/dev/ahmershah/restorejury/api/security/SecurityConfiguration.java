package dev.ahmershah.restorejury.api.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfiguration {

	public static final String INGEST_PATH = "/internal/v1/evidence";

	@Bean
	@Order(1)
	SecurityFilterChain ingestion(HttpSecurity http, @Value("${restorejury.ingest.token}") String token)
			throws Exception {
		if (!token.matches("[A-Za-z0-9._~+/-]{32,}={0,2}")) {
			throw new IllegalArgumentException("Configure a high-entropy bearer token of at least 32 characters");
		}
		byte[] expected = token.getBytes(StandardCharsets.UTF_8);
		return http.securityMatcher(INGEST_PATH)
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(csrf -> csrf.ignoringRequestMatchers(INGEST_PATH))
			.authorizeHttpRequests(authorize -> authorize.requestMatchers(HttpMethod.POST, INGEST_PATH)
				.hasAuthority("SCOPE_evidence:write")
				.anyRequest()
				.denyAll())
			.oauth2ResourceServer(resource -> resource.opaqueToken(opaque -> opaque.introspector(candidate -> {
				if (!MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.UTF_8))) {
					throw new BadOpaqueTokenException("Invalid ingestion token");
				}
				return new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "restorejury-operator"),
						List.of(new SimpleGrantedAuthority("SCOPE_evidence:write")));
			})))
			.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain fallback(HttpSecurity http) throws Exception {
		return http.authorizeHttpRequests(authorize -> authorize.anyRequest().denyAll()).build();
	}

}

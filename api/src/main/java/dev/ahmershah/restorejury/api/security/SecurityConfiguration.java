package dev.ahmershah.restorejury.api.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfiguration {

	public static final String INGEST_PATH = "/internal/v1/evidence";

	@Bean
	@Order(1)
	SecurityFilterChain ingestion(HttpSecurity http, @Value("${restorejury.ingest.token}") String token)
			throws Exception {
		if (!token.matches("[A-Za-z0-9._~+/-]{32,}={0,2}")) {
			throw new IllegalArgumentException("Configure a high-entropy bearer token of at least 32 characters");
		}
		return http.securityMatcher(INGEST_PATH)
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(csrf -> csrf.ignoringRequestMatchers(INGEST_PATH))
			.authorizeHttpRequests(authorize -> authorize.requestMatchers(HttpMethod.POST, INGEST_PATH)
				.hasAuthority("SCOPE_evidence:write")
				.anyRequest()
				.denyAll())
			.oauth2ResourceServer(resource -> resource.opaqueToken(
					opaque -> opaque.introspector(introspector(token, "restorejury-operator", "SCOPE_evidence:write"))))
			.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain readers(HttpSecurity http, @Value("${restorejury.read.token:}") String token,
			@Value("${restorejury.ingest.token}") String ingestionToken) throws Exception {
		if (!token.isEmpty() && (!token.matches("[A-Za-z0-9._~+/-]{32,}={0,2}") || token.equals(ingestionToken))) {
			throw new IllegalArgumentException("Configure a distinct high-entropy read token");
		}
		return http.securityMatcher("/api/v1/**", "/actuator/prometheus")
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(
					authorize -> authorize.requestMatchers(HttpMethod.GET, "/api/v1/**", "/actuator/prometheus")
						.hasAuthority("SCOPE_evidence:read")
						.anyRequest()
						.denyAll())
			.oauth2ResourceServer(resource -> resource.opaqueToken(
					opaque -> opaque.introspector(introspector(token, "restorejury-reader", "SCOPE_evidence:read"))))
			.build();
	}

	@Bean
	@Order(3)
	SecurityFilterChain fallback(HttpSecurity http) throws Exception {
		return http
			.authorizeHttpRequests(authorize -> authorize.dispatcherTypeMatchers(DispatcherType.ERROR)
				.permitAll()
				.requestMatchers(HttpMethod.GET, "/", "/dashboard", "/runs/*", "/assets/**", "/favicon.svg",
						"/robots.txt", "/sitemap.xml", "/llms.txt", "/llms-full.txt")
				.permitAll()
				.requestMatchers(HttpMethod.HEAD, "/", "/dashboard", "/runs/*", "/assets/**", "/favicon.svg",
						"/robots.txt", "/sitemap.xml", "/llms.txt", "/llms-full.txt")
				.permitAll()
				.requestMatchers(HttpMethod.GET, "/actuator/health")
				.permitAll()
				.anyRequest()
				.denyAll())
			.build();
	}

	private static OpaqueTokenIntrospector introspector(String token, String subject, String authority) {
		byte[] expected = token.getBytes(StandardCharsets.UTF_8);
		return candidate -> {
			if (expected.length == 0 || !MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.UTF_8))) {
				throw new BadOpaqueTokenException("Invalid bearer token");
			}
			return new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", subject),
					List.of(new SimpleGrantedAuthority(authority)));
		};
	}

}

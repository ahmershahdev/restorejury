package dev.ahmershah.restorejury.api.security;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RequestRateLimitTests {

	@Test
	void enforcesBurstAcrossThreadsRefillsAndExpiresIdleKeys() {
		var clock = new AtomicLong();
		var buckets = new TokenBuckets(2, clock::get);
		var policy = new TokenBuckets.Policy(10, 5);
		long admitted = IntStream.range(0, 100)
			.parallel()
			.filter(index -> buckets.retryAfter("one", policy) == 0)
			.count();
		assertEquals(5, admitted);
		assertEquals(6, buckets.retryAfter("one", policy));
		assertEquals(0, buckets.retryAfter("two", policy));
		assertTrue(buckets.retryAfter("three", policy) > 0);
		clock.addAndGet(Duration.ofSeconds(6).toNanos());
		assertEquals(0, buckets.retryAfter("one", policy));
		assertTrue(buckets.retryAfter("one", policy) > 0);
		clock.addAndGet(Duration.ofMinutes(2).toNanos());
		assertEquals(0, buckets.retryAfter("three", policy));
	}

	@Test
	void isolatesRequestGroupsAndRejectsSpoofedForwardedAddresses() throws Exception {
		var filter = new RequestRateLimitFilter(new TokenBuckets(16, () -> 0L), 1, 1, 1, 1);
		assertEquals(200, request(filter, "/api/v1/trials", "192.0.2.1", "198.51.100.1").getStatus());
		var rejected = request(filter, "/api/v1/runs", "192.0.2.1", "198.51.100.2");
		assertEquals(429, rejected.getStatus());
		assertEquals("60", rejected.getHeader("Retry-After"));
		assertEquals("no-store", rejected.getHeader("Cache-Control"));
		assertEquals(200, request(filter, "/session", "192.0.2.1", "198.51.100.2").getStatus());
		assertEquals(200, request(filter, SecurityConfiguration.INGEST_PATH, "192.0.2.1", "198.51.100.2").getStatus());
		assertEquals(200, request(filter, "/api/v1/runs", "192.0.2.2", "198.51.100.2").getStatus());
		assertEquals(200, request(filter, "/assets/index.js", "192.0.2.1", "198.51.100.2").getStatus());
	}

	@Test
	void separatesAuthenticatedIntegritySubjectsFromSharedNetworkPeer() throws Exception {
		var filter = new RequestRateLimitFilter(new TokenBuckets(16, () -> 0L), 1, 1, 1, 1);
		assertEquals(200, integrityRequest(filter, "viewer", false));
		assertEquals(429, integrityRequest(filter, "viewer", false));
		assertEquals(200, integrityRequest(filter, "operator", false));
		assertEquals(200, integrityRequest(filter, "operator", true));
		assertEquals(429, integrityRequest(filter, "viewer", true));
		assertEquals(429, request(filter, "/api/v1/integrity/verify", "192.0.2.1", "198.51.100.2").getStatus());
	}

	@Test
	void rejectsInvalidRatePolicies() {
		assertThrows(IllegalArgumentException.class, () -> new TokenBuckets.Policy(0, 1));
		assertThrows(IllegalArgumentException.class, () -> new TokenBuckets.Policy(100_001, 1));
		assertThrows(IllegalArgumentException.class, () -> new TokenBuckets.Policy(1, 0));
		assertThrows(IllegalArgumentException.class, () -> new TokenBuckets.Policy(1, 2));
	}

	@Test
	void preservesRecentlyActiveBucketsDuringIdlePruning() {
		var clock = new AtomicLong();
		var buckets = new TokenBuckets(2, clock::get);
		var policy = new TokenBuckets.Policy(1, 1);
		assertEquals(0, buckets.retryAfter("one", policy));
		assertEquals(0, buckets.retryAfter("two", policy));
		clock.addAndGet(Duration.ofSeconds(2).toNanos());
		assertEquals(60, buckets.retryAfter("three", policy));
		assertTrue(buckets.retryAfter("one", policy) > 0);
	}

	@Test
	void usesPeerQuotaWhenAuthenticationIsInvalidOrSessionDisappears() throws Exception {
		var filter = new RequestRateLimitFilter(new TokenBuckets(16, () -> 0L), 1, 1, 1, 1);
		var request = new MockHttpServletRequest("POST", "/api/v1/integrity/verify") {
			@Override
			public jakarta.servlet.http.HttpSession getSession(boolean create) {
				throw new IllegalStateException("Session expired during logout");
			}
		};
		request.setServletPath("/api/v1/integrity/verify");
		request.setRemoteAddr("192.0.2.1");
		var response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		assertEquals(200, response.getStatus());
		for (var auth : java.util.List.of(UsernamePasswordAuthenticationToken.unauthenticated("fixture", ""),
				UsernamePasswordAuthenticationToken.authenticated("fixture", "", java.util.List.of()))) {
			var invalid = new MockHttpServletRequest("POST", "/api/v1/integrity/verify");
			invalid.setServletPath("/api/v1/integrity/verify");
			invalid.setRemoteAddr("192.0.2.1");
			var session = new MockHttpSession();
			session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
					new SecurityContextImpl(auth));
			invalid.setSession(session);
			var denied = new MockHttpServletResponse();
			filter.doFilter(invalid, denied, new MockFilterChain());
			assertEquals(429, denied.getStatus());
		}
	}

	private int integrityRequest(RequestRateLimitFilter filter, String subject, boolean bearer) throws Exception {
		var user = mock(OidcUser.class);
		when(user.getSubject()).thenReturn(subject);
		var authentication = UsernamePasswordAuthenticationToken.authenticated(user, "", java.util.List.of());
		var session = new MockHttpSession();
		session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
				new SecurityContextImpl(authentication));
		var request = new MockHttpServletRequest("POST", "/api/v1/integrity/verify");
		request.setServletPath("/api/v1/integrity/verify");
		request.setRemoteAddr("192.0.2.1");
		request.setSession(session);
		if (bearer) {
			request.addHeader("Authorization", "Bearer fixture");
		}
		var response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		return response.getStatus();
	}

	private MockHttpServletResponse request(RequestRateLimitFilter filter, String path, String peer, String forwarded)
			throws Exception {
		var request = new MockHttpServletRequest("GET", path);
		request.setServletPath(path);
		request.setRemoteAddr(peer);
		request.addHeader("X-Forwarded-For", forwarded);
		var response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		return response;
	}

}

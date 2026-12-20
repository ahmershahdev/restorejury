package dev.ahmershah.restorejury.api.security;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

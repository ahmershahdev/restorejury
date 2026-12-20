package dev.ahmershah.restorejury.api.security;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RequestRateLimitFilter extends OncePerRequestFilter {

	private final TokenBuckets buckets;

	private final Map<String, TokenBuckets.Policy> policies;

	private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();

	@Autowired
	public RequestRateLimitFilter(@Value("${restorejury.rate.read:600}") int read,
			@Value("${restorejury.rate.ingest:300}") int ingest, @Value("${restorejury.rate.auth:120}") int auth,
			@Value("${restorejury.rate.integrity:6}") int integrity) {
		this(new TokenBuckets(8192, System::nanoTime), read, ingest, auth, integrity);
	}

	RequestRateLimitFilter(TokenBuckets buckets, int read, int ingest, int auth, int integrity) {
		this.buckets = buckets;
		this.policies = Map.of("read", policy(read, 60), "ingest", policy(ingest, 50), "auth", policy(auth, 20),
				"integrity", policy(integrity, 3));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String group = group(request.getServletPath());
		long wait = group == null ? 0
				: this.buckets.retryAfter(group + ":" + client(group, request), this.policies.get(group));
		if (wait == 0) {
			chain.doFilter(request, response);
			return;
		}
		response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
		response.setHeader("Retry-After", Long.toString(wait));
		response.setHeader("Cache-Control", "no-store");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setContentType("application/json;charset=UTF-8");
		response.getWriter().write("{\"error\":\"rate_limit_exceeded\"}");
	}

	private static TokenBuckets.Policy policy(int perMinute, int burst) {
		return new TokenBuckets.Policy(perMinute, Math.min(perMinute, burst));
	}

	private String client(String group, HttpServletRequest request) {
		if (group.equals("integrity") && request.getHeader("Authorization") == null) {
			try {
				var authentication = this.sessions.loadDeferredContext(request).get().getAuthentication();
				if (authentication != null && authentication.isAuthenticated()
						&& authentication.getPrincipal() instanceof OidcUser user) {
					return "subject:" + user.getSubject();
				}
			}
			catch (IllegalStateException ignored) {
				// A concurrent logout may invalidate the session.
			}
		}
		return "peer:" + request.getRemoteAddr();
	}

	private static String group(String path) {
		if (path.equals(SecurityConfiguration.INGEST_PATH)) {
			return "ingest";
		}
		if (path.equals("/api/v1/integrity/verify")) {
			return "integrity";
		}
		if (path.equals("/session") || path.equals("/logout") || path.startsWith("/oauth2/")
				|| path.startsWith("/login/")) {
			return "auth";
		}
		if (path.startsWith("/api/v1/") || path.equals("/actuator/prometheus") || path.equals("/")
				|| path.equals("/dashboard") || path.startsWith("/runs/")) {
			return "read";
		}
		return null;
	}

}

package dev.ahmershah.restorejury.api.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import dev.ahmershah.restorejury.api.security.CspNonce;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class DashboardController {

	@GetMapping({ "/", "/dashboard", "/runs/{id}" })
	public ResponseEntity<String> dashboard(HttpServletRequest request) throws IOException {
		var index = new ClassPathResource("web/index.html");
		if (!index.exists()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Dashboard build is unavailable");
		}
		String nonce = CspNonce.create();
		String html = index.getContentAsString(StandardCharsets.UTF_8);
		var response = ResponseEntity.ok()
			.contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
			.cacheControl(CacheControl.noStore())
			.header("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce
					+ "' 'strict-dynamic'; style-src 'self' 'nonce-" + nonce
					+ "'; img-src 'self'; font-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
			.header("Referrer-Policy", "strict-origin-when-cross-origin");
		if (!request.getServletPath().equals("/")) {
			response.header("X-Robots-Tag", "noindex, nofollow");
			String runCrumb = request.getServletPath().startsWith("/runs/")
					? ", {\"@type\":\"ListItem\",\"position\":3,\"name\":\"Run evidence\"}" : "";
			html = html.replace("</head>",
					"""
									<script type="application/ld+json" nonce="__RESTOREJURY_NONCE__">
									{"@context":"https://schema.org","@type":"BreadcrumbList","itemListElement":[
									{"@type":"ListItem","position":1,"name":"Home","item":"https://restorejury.ahmershah.dev/"},
							{"@type":"ListItem","position":2,"name":"Recovery overview","item":"https://restorejury.ahmershah.dev/dashboard"}%s]}
									</script></head>
							"""
						.formatted(runCrumb));
		}
		return response.body(html.replace("__RESTOREJURY_NONCE__", nonce));
	}

	@GetMapping({ "/favicon.svg", "/robots.txt", "/sitemap.xml", "/llms.txt", "/llms-full.txt" })
	public ResponseEntity<Resource> publicFile(HttpServletRequest request) {
		var resource = new ClassPathResource("web" + request.getServletPath());
		if (!resource.exists()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return ResponseEntity.ok()
			.contentType(MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM))
			.cacheControl(CacheControl.maxAge(Duration.ofMinutes(15)).cachePublic().mustRevalidate())
			.body(resource);
	}

}

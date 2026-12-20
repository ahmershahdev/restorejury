package dev.ahmershah.restorejury.api.evidence;

import java.time.LocalDate;

import dev.ahmershah.restorejury.api.security.CspNonce;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class EvidenceReportController {

	private final EvidenceReport reports;

	public EvidenceReportController(EvidenceReport reports) {
		this.reports = reports;
	}

	@GetMapping("/api/v1/reports/{uid}")
	public ResponseEntity<?> report(@PathVariable String uid,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@RequestParam(defaultValue = "json") String format) {
		if (!format.equals("json") && !format.equals("html")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected json or html");
		}
		var report = this.reports.create(uid, from, to);
		var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
		if (format.equals("json")) {
			return response.contentType(MediaType.APPLICATION_JSON).body(report);
		}
		String nonce = CspNonce.create();
		return response.contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
			.header("Content-Security-Policy",
					"default-src 'none'; style-src 'nonce-" + nonce
							+ "'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
			.header("X-Robots-Tag", "noindex, nofollow")
			.body(PrintableEvidenceReport.render(report, nonce));
	}

}

package dev.ahmershah.restorejury.api.evidence;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IntegrityController {

	private final EvidenceVerifier verifier;

	public IntegrityController(EvidenceVerifier verifier) {
		this.verifier = verifier;
	}

	@PostMapping("/api/v1/integrity/verify")
	public ResponseEntity<EvidenceVerifier.Verification> verify() {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(this.verifier.verify());
	}

}

package dev.ahmershah.restorejury.api.evidence;

import java.io.IOException;

import dev.ahmershah.restorejury.api.security.SecurityConfiguration;
import dev.ahmershah.restorejury.core.RunEvidence;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class EvidenceIngestionController {

	private static final int MAXIMUM_BYTES = 512 * 1024;

	private final EvidenceRepository repository;

	private final JsonMapper json;

	public EvidenceIngestionController(EvidenceRepository repository, JsonMapper json) {
		this.repository = repository;
		this.json = json;
	}

	@PostMapping(path = SecurityConfiguration.INGEST_PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<Void> publish(HttpServletRequest request) throws IOException {
		byte[] body = request.getInputStream().readNBytes(MAXIMUM_BYTES + 1);
		if (body.length > MAXIMUM_BYTES) {
			return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
		}
		RunEvidence evidence;
		try {
			evidence = this.json.readValue(body, RunEvidence.class);
			if (evidence == null) {
				return ResponseEntity.badRequest().build();
			}
		}
		catch (JacksonException | IllegalArgumentException ex) {
			return ResponseEntity.badRequest().build();
		}
		try {
			return ResponseEntity.status(this.repository.save(evidence) ? HttpStatus.CREATED : HttpStatus.NO_CONTENT)
				.build();
		}
		catch (EvidenceRepository.EvidenceConflictException ex) {
			return ResponseEntity.status(HttpStatus.CONFLICT).build();
		}
	}

}

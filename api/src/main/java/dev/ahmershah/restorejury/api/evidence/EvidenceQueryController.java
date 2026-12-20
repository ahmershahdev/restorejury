package dev.ahmershah.restorejury.api.evidence;

import java.util.UUID;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class EvidenceQueryController {

	private final EvidenceRepository repository;

	public EvidenceQueryController(EvidenceRepository repository) {
		this.repository = repository;
	}

	@GetMapping("/runs")
	public EvidencePage<RunEvidence> runs(@RequestParam(defaultValue = "30") int limit,
			@RequestParam(required = false) String cursor, @RequestParam(required = false) String trialUid,
			@RequestParam(required = false) Phase verdict) {
		validate(limit, trialUid, verdict);
		return this.repository.runs(limit, cursor, trialUid, verdict);
	}

	@GetMapping("/runs/{id}")
	public RunEvidence run(@PathVariable UUID id) {
		return this.repository.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	@GetMapping("/trials")
	public EvidencePage<TrialSummary> trials(@RequestParam(defaultValue = "30") int limit,
			@RequestParam(required = false) String cursor) {
		validate(limit, null, null);
		return this.repository.trials(limit, cursor).map(TrialSummary::from);
	}

	@GetMapping("/trials/{uid}")
	public TrialSummary trial(@PathVariable String uid) {
		return this.repository.latestTrial(uid)
			.map(TrialSummary::from)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	@GetMapping("/verdicts")
	public EvidencePage<VerdictSummary> verdicts(@RequestParam(defaultValue = "30") int limit,
			@RequestParam(required = false) String cursor, @RequestParam(required = false) String trialUid,
			@RequestParam(required = false) Phase verdict) {
		return runs(limit, cursor, trialUid, verdict).map(VerdictSummary::from);
	}

	@GetMapping(path = "/openapi.yaml", produces = "application/yaml")
	public Resource openApi() {
		return new ClassPathResource("openapi.yaml");
	}

	private static void validate(int limit, String trialUid, Phase verdict) {
		if (limit < 1 || limit > 100 || (trialUid != null && trialUid.length() > 128)
				|| (verdict != null && !verdict.isTerminal())) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid evidence filters");
		}
	}

	public record TrialSummary(RunEvidence.Trial trial, UUID lastRunId, Phase lastVerdict, String lastFinishedAt,
			RunEvidence.DataAge dataAge, Long recoveryTimeMillis) {
		static TrialSummary from(RunEvidence evidence) {
			var durations = evidence.phaseDurationsMillis();
			Long recovery = durations.containsKey("Restoring") ? durations.getOrDefault("Fetching", 0L)
					+ durations.get("Restoring") + durations.getOrDefault("Checking", 0L) : null;
			return new TrialSummary(evidence.trial(), evidence.id(), evidence.verdict(), evidence.finishedAt(),
					evidence.dataAge(), recovery);
		}
	}

	public record VerdictSummary(UUID runId, String trialUid, Phase verdict, String reason, String finishedAt) {
		static VerdictSummary from(RunEvidence evidence) {
			return new VerdictSummary(evidence.id(), evidence.trial().uid(), evidence.verdict(), evidence.reason(),
					evidence.finishedAt());
		}
	}

}

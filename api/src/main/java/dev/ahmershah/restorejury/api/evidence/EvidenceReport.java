package dev.ahmershah.restorejury.api.evidence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class EvidenceReport {

	private final EvidenceRepository repository;

	private final EvidenceVerifier verifier;

	public EvidenceReport(EvidenceRepository repository, EvidenceVerifier verifier) {
		this.repository = repository;
		this.verifier = verifier;
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Report create(String uid, LocalDate from, LocalDate to) {
		if (uid.length() > 128 || from.getYear() < 1 || to.getYear() > 9999 || from.isAfter(to)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid report date range");
		}
		RunEvidence.Trial trial = this.repository.latestTrial(uid)
			.map(RunEvidence::trial)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		var entries = this.repository.report(uid, from.atStartOfDay().atOffset(ZoneOffset.UTC),
				to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
		return new Report(trial, from.toString(), to.toString(), Instant.now().toString(), count(entries, Phase.Passed),
				count(entries, Phase.Failed), count(entries, Phase.Error), this.verifier.verify(), entries);
	}

	private static long count(List<EvidenceRepository.ReportEntry> entries, Phase phase) {
		return entries.stream().filter(entry -> entry.evidence().verdict() == phase).count();
	}

	public record Report(RunEvidence.Trial trial, String from, String to, String generatedAt, long passed, long failed,
			long errors, EvidenceVerifier.Verification chain, List<EvidenceRepository.ReportEntry> entries) {
	}

}

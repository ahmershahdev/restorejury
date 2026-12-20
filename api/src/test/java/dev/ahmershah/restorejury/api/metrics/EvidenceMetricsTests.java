package dev.ahmershah.restorejury.api.metrics;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.ahmershah.restorejury.api.evidence.EvidenceRepository;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvidenceMetricsTests {

	@Test
	void computesOverdueFromTheLocalCronAndGracePeriod() {
		RunEvidence evidence = evidence(Phase.Passed);
		assertFalse(EvidenceMetrics.overdue(evidence, Instant.parse("2026-12-20T04:04:59Z")));
		assertTrue(EvidenceMetrics.overdue(evidence, Instant.parse("2026-12-20T04:05:00Z")));
	}

	@Test
	void replacesStaleVerdictsAndSignalsRefreshFailures() {
		EvidenceRepository repository = mock(EvidenceRepository.class);
		when(repository.latestTrials()).thenReturn(List.of(evidence(Phase.Failed)))
			.thenReturn(List.of(evidence(Phase.Passed)))
			.thenThrow(new IllegalStateException("fixture"));
		var registry = new SimpleMeterRegistry();
		try {
			EvidenceMetrics metrics = new EvidenceMetrics(repository, registry);
			metrics.refresh();
			assertEquals(1.0, registry.get("restorejury.trial.last.verdict").tag("verdict", "Failed").gauge().value());
			metrics.refresh();
			assertNull(registry.find("restorejury.trial.last.verdict").tag("verdict", "Failed").gauge());
			assertEquals(1.0, registry.get("restorejury.trial.last.verdict").tag("verdict", "Passed").gauge().value());
			assertEquals(1.0, registry.get("restorejury.metrics.refresh.success").gauge().value());
			metrics.refresh();
			assertEquals(0.0, registry.get("restorejury.metrics.refresh.success").gauge().value());
			assertEquals(1.0, registry.get("restorejury.trial.last.verdict").tag("verdict", "Passed").gauge().value());
		}
		finally {
			registry.close();
		}
	}

	private static RunEvidence evidence(Phase verdict) {
		var trial = new RunEvidence.Trial("fixture-uid", "default", "accounts", 1, "PostgreSQL", "18", "0 9 * * *",
				"Asia/Karachi", 300);
		return new RunEvidence(UUID.randomUUID(), trial, "run-1", verdict, "fixture", null, "2026-12-19T04:00:10Z",
				List.of(), Map.of("Restoring", 1000L), null);
	}

}

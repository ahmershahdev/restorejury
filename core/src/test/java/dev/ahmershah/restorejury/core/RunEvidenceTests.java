package dev.ahmershah.restorejury.core;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RunEvidenceTests {

	private static final String FINISHED = "2026-12-20T09:00:00Z";

	private static final RunEvidence.Trial TRIAL = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL",
			"18", null, "UTC", 300);

	@Test
	void requiresTerminalVerdictAndValidTimings() {
		var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence(UUID.randomUUID(), trial, "run",
				Phase.Cleaning, "Cleaning", null, "2026-12-20T09:00:00Z", List.of(), Map.of(), null));
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence.DataAge("2026-12-20T09:00:00Z", -1));
	}

	@Test
	void normalizesOptionalMeasurementsAndPreservesValidEvidence() {
		var empty = new RunEvidence(UUID.randomUUID(), TRIAL, "run", Phase.Passed, "Passed", null, FINISHED, null, null,
				null, null);
		assertEquals(List.of(), empty.checks());
		assertEquals(Map.of(), empty.phaseDurationsMillis());
		assertEquals(List.of(), empty.events());
		assertEquals(List.of(), new RunEvidence(UUID.randomUUID(), TRIAL, "run", Phase.Passed, "Passed", null, FINISHED,
				null, null, null)
			.events());
		assertNull(RunEvidence.recoveryTimeMillis(empty));
		var check = new CheckResult("rows", Phase.Passed, "Matched", 10);
		var event = new RunEvidence.Event(FINISHED, Phase.Passed, "Complete");
		var age = new RunEvidence.DataAge("2026-12-20T09:00:00+00:00", 0);
		var complete = new RunEvidence(UUID.randomUUID(), TRIAL, "run", Phase.Passed, "Passed",
				"2026-12-20T08:00:00+00:00", FINISHED, List.of(check),
				Map.of("Fetching", 20L, "Restoring", 40L, "Checking", 30L), age, List.of(event));
		assertEquals("2026-12-20T08:00:00Z", complete.startedAt());
		assertEquals(FINISHED, complete.dataAge().newestDataAt());
		assertEquals(90L, RunEvidence.recoveryTimeMillis(complete));
		assertEquals(List.of(event), complete.events());
	}

	@Test
	void rejectsMalformedOrOversizedEvidence() {
		var check = new CheckResult("rows", Phase.Passed, "Matched", 0);
		var event = new RunEvidence.Event(FINISHED, Phase.Passed, "Complete");
		assertThrows(IllegalArgumentException.class, () -> evidence(null, List.of(), Map.of(), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> evidence(Phase.Passed, Collections.nCopies(101, check), Map.of(), List.of()));
		assertThrows(IllegalArgumentException.class, () -> evidence(Phase.Passed,
				List.of(new CheckResult("rows", Phase.Passed, "Matched", -1)), Map.of(), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> evidence(Phase.Passed, List.of(), Map.of("Passed", 1L), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> evidence(Phase.Passed, List.of(), Map.of("Checking", -1L), List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> evidence(Phase.Passed, List.of(), Map.of(), Collections.nCopies(9, event)));
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence.Event(FINISHED, Phase.Passed, null));
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence.Event(FINISHED, Phase.Passed, " "));
		assertThrows(IllegalArgumentException.class,
				() -> new RunEvidence.Event(FINISHED, Phase.Passed, "x".repeat(2049)));
	}

	@Test
	void validatesTrialMetadataBoundaries() {
		assertEquals("MySQL", trial("MySQL", 1, 86400, "0 2 * * *").engine());
		assertThrows(IllegalArgumentException.class, () -> trial("SQLite", 1, 300, null));
		assertThrows(IllegalArgumentException.class, () -> trial("PostgreSQL", 0, 300, null));
		assertThrows(IllegalArgumentException.class, () -> trial("PostgreSQL", 1, 0, null));
		assertThrows(IllegalArgumentException.class, () -> trial("PostgreSQL", 1, 86401, null));
		assertThrows(IllegalArgumentException.class, () -> trial("PostgreSQL", 1, 300, "x".repeat(129)));
	}

	private static RunEvidence.Trial trial(String engine, long generation, int timeout, String schedule) {
		return new RunEvidence.Trial("uid", "default", "accounts", generation, engine, "18", schedule, "UTC", timeout);
	}

	private static RunEvidence evidence(Phase phase, List<CheckResult> checks, Map<String, Long> durations,
			List<RunEvidence.Event> events) {
		return new RunEvidence(UUID.randomUUID(), TRIAL, "run", phase, "Reason", null, FINISHED, checks, durations,
				null, events);
	}

}

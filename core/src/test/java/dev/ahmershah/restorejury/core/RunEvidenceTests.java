package dev.ahmershah.restorejury.core;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class RunEvidenceTests {

	@Test
	void requiresTerminalVerdictAndValidTimings() {
		var trial = new RunEvidence.Trial("uid", "default", "accounts", 1, "PostgreSQL", "18", null, "UTC", 300);
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence(UUID.randomUUID(), trial, "run",
				Phase.Cleaning, "Cleaning", null, "2026-12-20T09:00:00Z", List.of(), Map.of(), null));
		assertThrows(IllegalArgumentException.class, () -> new RunEvidence.DataAge("2026-12-20T09:00:00Z", -1));
	}

}

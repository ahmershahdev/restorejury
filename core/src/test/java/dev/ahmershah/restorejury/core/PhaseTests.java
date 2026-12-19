package dev.ahmershah.restorejury.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseTests {

	@ParameterizedTest
	@EnumSource(value = Phase.class, names = { "Passed", "Failed", "Error" })
	void terminalPhases(Phase phase) {
		assertTrue(phase.isTerminal());
	}

	@ParameterizedTest
	@EnumSource(value = Phase.class, mode = EnumSource.Mode.EXCLUDE, names = { "Passed", "Failed", "Error" })
	void activePhases(Phase phase) {
		assertFalse(phase.isTerminal());
	}

}

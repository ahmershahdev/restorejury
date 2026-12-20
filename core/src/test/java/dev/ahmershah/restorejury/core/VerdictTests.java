package dev.ahmershah.restorejury.core;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VerdictTests {

	@Test
	void passesOnlyWhenAllChecksPass() {
		assertEquals(Phase.Passed, Verdict.fromChecks(List.of(check(Phase.Passed), check(Phase.Passed))).phase());
	}

	@Test
	void mismatchFails() {
		assertEquals(Phase.Failed, Verdict.fromChecks(List.of(check(Phase.Passed), check(Phase.Failed))).phase());
		var first = new CheckResult("first", Phase.Failed, "Mismatch", 1);
		assertEquals(new Verdict(Phase.Failed, "first: Mismatch"),
				Verdict.fromChecks(List.of(first, check(Phase.Failed))));
	}

	@Test
	void rejectsNonterminalResults() {
		assertThrows(IllegalArgumentException.class, () -> check(Phase.Pending));
		assertThrows(IllegalArgumentException.class, () -> new Verdict(Phase.Restoring, "Incomplete"));
	}

	@Test
	void incompleteTrialTakesPrecedenceOverFailure() {
		assertEquals(Phase.Error, Verdict.fromChecks(List.of(check(Phase.Failed), check(Phase.Error))).phase());
		assertEquals(Phase.Error, Verdict.fromChecks(List.of()).phase());
	}

	private static CheckResult check(Phase phase) {
		return new CheckResult("fixture", phase, "fixture reason", 1);
	}

}

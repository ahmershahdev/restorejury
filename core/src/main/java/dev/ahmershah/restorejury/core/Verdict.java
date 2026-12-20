package dev.ahmershah.restorejury.core;

import java.util.List;

public record Verdict(Phase phase, String reason) {

	public Verdict {
		if (!phase.isTerminal()) {
			throw new IllegalArgumentException("A verdict must be terminal");
		}
	}

	public static Verdict fromChecks(List<CheckResult> checks) {
		if (checks.isEmpty()) {
			return new Verdict(Phase.Error, "No checks completed");
		}
		CheckResult firstFailure = null;
		for (CheckResult check : checks) {
			if (check.phase() == Phase.Error) {
				return new Verdict(Phase.Error, check.name() + ": " + check.reason());
			}
			if (firstFailure == null && check.phase() == Phase.Failed) {
				firstFailure = check;
			}
		}
		if (firstFailure != null) {
			return new Verdict(Phase.Failed, firstFailure.name() + ": " + firstFailure.reason());
		}
		return new Verdict(Phase.Passed, "All checks passed");
	}

}

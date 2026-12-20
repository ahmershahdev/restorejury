package dev.ahmershah.restorejury.core;

public record CheckResult(String name, Phase phase, String reason, long durationMillis) {

	public CheckResult {
		if (!phase.isTerminal()) {
			throw new IllegalArgumentException("A check must have a verdict");
		}
	}

}

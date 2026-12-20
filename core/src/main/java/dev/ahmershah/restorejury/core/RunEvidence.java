package dev.ahmershah.restorejury.core;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record RunEvidence(UUID id, Trial trial, String runName, Phase verdict, String reason, String startedAt,
		String finishedAt, List<CheckResult> checks, Map<String, Long> phaseDurationsMillis, DataAge dataAge) {

	public RunEvidence {
		Objects.requireNonNull(id);
		Objects.requireNonNull(trial);
		validateText(runName, 253);
		validateText(reason, 2048);
		if (verdict == null || !verdict.isTerminal()) {
			throw new IllegalArgumentException("Evidence requires a terminal verdict");
		}
		finishedAt = Instant.parse(finishedAt).toString();
		if (startedAt != null) {
			startedAt = Instant.parse(startedAt).toString();
		}
		checks = checks == null ? List.of() : List.copyOf(checks);
		phaseDurationsMillis = phaseDurationsMillis == null ? Map.of() : Map.copyOf(phaseDurationsMillis);
		if (checks.size() > 100 || checks.stream().anyMatch(check -> check.durationMillis() < 0)
				|| phaseDurationsMillis.entrySet()
					.stream()
					.anyMatch(entry -> Phase.valueOf(entry.getKey()).isTerminal() || entry.getValue() < 0)) {
			throw new IllegalArgumentException("Invalid evidence measurements");
		}
	}

	public record Trial(String uid, String namespace, String name, long generation, String engine, String engineVersion,
			String schedule, String timeZone, int timeLimitSeconds) {

		public Trial {
			validateText(uid, 128);
			validateText(namespace, 253);
			validateText(name, 253);
			validateText(engineVersion, 5);
			validateText(timeZone, 128);
			if (!List.of("PostgreSQL", "MySQL").contains(engine) || generation < 1 || timeLimitSeconds < 1
					|| timeLimitSeconds > 86400 || (schedule != null && schedule.length() > 128)) {
				throw new IllegalArgumentException("Invalid trial metadata");
			}
		}

	}

	private static void validateText(String text, int maximumLength) {
		if (text == null || text.isBlank() || text.length() > maximumLength) {
			throw new IllegalArgumentException("Invalid evidence text");
		}
	}

	public record DataAge(String newestDataAt, long seconds) {

		public DataAge {
			newestDataAt = Instant.parse(newestDataAt).toString();
			if (seconds < 0) {
				throw new IllegalArgumentException("Data age must be nonnegative");
			}
		}

	}

	public static Long recoveryTimeMillis(RunEvidence evidence) {
		var durations = evidence.phaseDurationsMillis();
		return durations.containsKey("Restoring") ? durations.getOrDefault("Fetching", 0L) + durations.get("Restoring")
				+ durations.getOrDefault("Checking", 0L) : null;
	}

}

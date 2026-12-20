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
		Objects.requireNonNull(runName);
		Objects.requireNonNull(reason);
		if (verdict == null || !verdict.isTerminal()) {
			throw new IllegalArgumentException("Evidence requires a terminal verdict");
		}
		finishedAt = Instant.parse(finishedAt).toString();
		if (startedAt != null) {
			startedAt = Instant.parse(startedAt).toString();
		}
		checks = checks == null ? List.of() : List.copyOf(checks);
		phaseDurationsMillis = phaseDurationsMillis == null ? Map.of() : Map.copyOf(phaseDurationsMillis);
	}

	public record Trial(String uid, String namespace, String name, long generation, String engine, String engineVersion,
			String schedule, String timeZone, int timeLimitSeconds) {

		public Trial {
			Objects.requireNonNull(uid);
			Objects.requireNonNull(namespace);
			Objects.requireNonNull(name);
			Objects.requireNonNull(engine);
			Objects.requireNonNull(engineVersion);
			Objects.requireNonNull(timeZone);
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

}

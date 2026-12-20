package dev.ahmershah.restorejury.operator.resources;

import java.util.List;

public record TrialSpec(BackupSource source, Engine engine, String engineVersion, String schedule,
		List<SqlCheck> checks, int timeLimitSeconds) {

	public enum Engine {

		PostgreSQL, MySQL

	}

	public record BackupSource(String bucket, String key, String sha256, String region, String endpoint,
			String credentialSecret) {
	}

	public record SqlCheck(String name, String query, String expected) {
	}

	public TrialSpec {
		checks = checks == null ? List.of() : List.copyOf(checks);
	}

}

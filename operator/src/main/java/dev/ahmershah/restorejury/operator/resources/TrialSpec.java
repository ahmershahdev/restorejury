package dev.ahmershah.restorejury.operator.resources;

import java.util.List;

public record TrialSpec(BackupSource source, Engine engine, String engineVersion, String schedule,
		List<SqlCheck> checks, int timeLimitSeconds, String timeZone, ConcurrencyPolicy concurrencyPolicy,
		String dataAgeQuery) {

	public enum Engine {

		PostgreSQL, MySQL

	}

	public enum ConcurrencyPolicy {

		Forbid, Allow

	}

	public record BackupSource(String bucket, String key, String sha256, String region, String endpoint,
			String credentialSecret, Compression compression, String encryptionSecret) {

		public BackupSource {
			compression = compression == null ? Compression.None : compression;
		}

		public BackupSource(String bucket, String key, String sha256, String region, String endpoint,
				String credentialSecret) {
			this(bucket, key, sha256, region, endpoint, credentialSecret, null, null);
		}

	}

	public enum Compression {

		None, Gzip

	}

	public record SqlCheck(String name, String query, String expected) {
	}

	public TrialSpec {
		checks = checks == null ? List.of() : List.copyOf(checks);
		timeZone = timeZone == null ? "UTC" : timeZone;
		concurrencyPolicy = concurrencyPolicy == null ? ConcurrencyPolicy.Forbid : concurrencyPolicy;
	}

	public TrialSpec(BackupSource source, Engine engine, String engineVersion, String schedule, List<SqlCheck> checks,
			int timeLimitSeconds) {
		this(source, engine, engineVersion, schedule, checks, timeLimitSeconds, null, null, null);
	}

	public TrialSpec(BackupSource source, Engine engine, String engineVersion, String schedule, List<SqlCheck> checks,
			int timeLimitSeconds, String timeZone, ConcurrencyPolicy concurrencyPolicy) {
		this(source, engine, engineVersion, schedule, checks, timeLimitSeconds, timeZone, concurrencyPolicy, null);
	}

}

package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.ahmershah.restorejury.operator.backup.BackupDecoder;
import dev.ahmershah.restorejury.operator.backup.S3BackupFetcher;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.PodResource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

final class DatabaseWorkspace {

	static final String BACKUP_PATH = "/backup/backup.dump";

	private static final long MAXIMUM_BYTES = 2L * 1024 * 1024 * 1024;

	private final KubernetesClient client;

	private final String podName;

	DatabaseWorkspace(KubernetesClient client, String podName) {
		this.client = client;
		this.podName = podName;
	}

	void prepare(TrialRun run, Pod manifest, Duration timeout) {
		new RunWorkspace(this.client).open(run);
		var pod = RunWorkspace.createIfAbsent(this.client.resource(manifest));
		if (!run.getMetadata().getUid().equals(pod.getMetadata().getLabels().get(RunWorkspace.RUN_UID))) {
			throw new IllegalStateException("Database pod is not owned by this run");
		}
		PodResource resource = pod(run);
		resource
			.waitUntilCondition(
					candidate -> candidate != null && candidate.getStatus() != null
							&& (candidate.getStatus()
								.getConditions()
								.stream()
								.anyMatch(condition -> "Ready".equals(condition.getType())
										&& "True".equals(condition.getStatus()))
									|| "Failed".equals(candidate.getStatus().getPhase())
									|| "Succeeded".equals(candidate.getStatus().getPhase())),
					timeout.toMillis(), TimeUnit.MILLISECONDS);
		if (!resource.isReady()) {
			throw new IllegalStateException("Database pod terminated before readiness");
		}
	}

	void fetch(TrialRun run, Duration timeout) throws IOException {
		long started = System.nanoTime();
		var source = run.getSpec().trial().source();
		var secret = this.client.secrets()
			.inNamespace(run.getMetadata().getNamespace())
			.withName(source.credentialSecret())
			.require();
		Map<String, String> data = secret.getData();
		String accessKey = credential(data, "AWS_ACCESS_KEY_ID");
		String secretKey = credential(data, "AWS_SECRET_ACCESS_KEY");
		var credentials = data.containsKey("AWS_SESSION_TOKEN")
				? AwsSessionCredentials.create(accessKey, secretKey, credential(data, "AWS_SESSION_TOKEN"))
				: AwsBasicCredentials.create(accessKey, secretKey);
		String keyset = source.encryptionSecret() == null ? null
				: credential(this.client.secrets()
					.inNamespace(run.getMetadata().getNamespace())
					.withName(source.encryptionSecret())
					.require()
					.getData(), "tink-keyset.json");
		Path directory = RunStaging.create(run);
		Path file = directory.resolve("backup.dump");
		try (var fetcher = new S3BackupFetcher(source, StaticCredentialsProvider.create(credentials),
				remaining(timeout, started))) {
			fetcher.fetch(file, MAXIMUM_BYTES);
			var backup = BackupDecoder.decode(file, source, keyset, MAXIMUM_BYTES, remaining(timeout, started));
			stage(run, backup.file(), remaining(timeout, started), backup.checksum());
		}
		finally {
			RunStaging.remove(directory);
		}
	}

	void stage(TrialRun run, Path file, Duration timeout) throws IOException {
		stage(run, file, timeout, run.getSpec().trial().source().sha256());
	}

	private void stage(TrialRun run, Path file, Duration timeout, String expectedChecksum) throws IOException {
		if (!pod(run).file(BACKUP_PATH).upload(file)) {
			throw new IOException("Could not stage backup in the run workspace");
		}
		var checksum = commands(run).execute(timeout, "sha256sum", BACKUP_PATH);
		if (checksum.code() != 0 || !checksum.output().split("\\s+", 2)[0].equalsIgnoreCase(expectedChecksum)) {
			throw new IOException("Staged backup checksum does not match");
		}
	}

	private static Duration remaining(Duration timeout, long started) throws IOException {
		Duration remaining = timeout.minusNanos(System.nanoTime() - started);
		if (remaining.isNegative() || remaining.isZero()) {
			throw new IOException("Backup fetch exceeded the trial time limit");
		}
		return remaining;
	}

	boolean cleanup(TrialRun run) throws IOException {
		RunStaging.remove(run);
		return new RunWorkspace(this.client).close(run);
	}

	PodCommands commands(TrialRun run) {
		return new PodCommands(pod(run), this.podName);
	}

	static Instant readTimestamp(PodCommands.Result result) throws IOException {
		if (result.code() != 0) {
			throw new IOException("Data age query failed");
		}
		try {
			Instant timestamp = Instant.ofEpochSecond(Long.parseLong(result.output().strip()));
			if (timestamp.isBefore(Instant.parse("0001-01-01T00:00:00Z"))) {
				throw new DateTimeException("Timestamp predates supported date range");
			}
			return timestamp;
		}
		catch (NumberFormatException | DateTimeException ex) {
			throw new IOException("Data age query must return one integer Unix timestamp");
		}
	}

	private PodResource pod(TrialRun run) {
		return this.client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(this.podName);
	}

	private static String credential(Map<String, String> data, String key) {
		if (data == null || !data.containsKey(key)) {
			throw new IllegalStateException("Backup credential secret is incomplete");
		}
		return new String(Base64.getDecoder().decode(data.get(key)), StandardCharsets.UTF_8);
	}

}

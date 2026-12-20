package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.operator.backup.S3BackupFetcher;
import dev.ahmershah.restorejury.operator.reconcile.TrialExecution;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.PodResource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

public final class PostgresRestore implements TrialExecution {

	public static class RestoreFailedException extends IOException {

		public RestoreFailedException() {
			super("PostgreSQL rejected the backup");
		}

	}

	private final KubernetesClient client;

	public PostgresRestore(KubernetesClient client) {
		this.client = client;
	}

	@Override
	public void prepare(TrialRun run, Duration timeout) {
		String namespace = new RunWorkspace(this.client).open(run);
		var pod = RunWorkspace.createIfAbsent(this.client.resource(PostgresPod.manifest(run, namespace)));
		if (!run.getMetadata().getUid().equals(pod.getMetadata().getLabels().get(RunWorkspace.RUN_UID))) {
			throw new IllegalStateException("Database pod is not owned by this run");
		}
		pod(run).waitUntilReady(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
	}

	@Override
	public void fetch(TrialRun run, Duration timeout) throws IOException {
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
		Path directory = RunStaging.create(run);
		Path file = directory.resolve("backup.dump");
		try (var fetcher = new S3BackupFetcher(source, StaticCredentialsProvider.create(credentials), timeout)) {
			fetcher.fetch(file, 2L * 1024 * 1024 * 1024);
			stage(run, file, timeout);
		}
		finally {
			RunStaging.remove(directory);
		}
	}

	void stage(TrialRun run, Path file, Duration timeout) throws IOException {
		if (!pod(run).file(PostgresPod.BACKUP_PATH).upload(file)) {
			throw new IOException("Could not stage backup in the run workspace");
		}
		var checksum = new PodCommands(pod(run)).execute(timeout, "sha256sum", PostgresPod.BACKUP_PATH);
		if (checksum.code() != 0
				|| !checksum.output().split("\\s+", 2)[0].equalsIgnoreCase(run.getSpec().trial().source().sha256())) {
			throw new IOException("Staged backup checksum does not match");
		}
	}

	@Override
	public void restore(TrialRun run, Duration timeout) throws IOException {
		var commands = new PodCommands(pod(run));
		requireSuccess(commands.execute(timeout, "dropdb", "--if-exists", "--force", "trial"));
		requireSuccess(commands.execute(timeout, "createdb", "trial"));
		var archive = commands.execute(timeout, "pg_restore", "--list", PostgresPod.BACKUP_PATH);
		var result = archive.code() == 0
				? commands.execute(timeout, "pg_restore", "--exit-on-error", "--single-transaction", "--no-owner",
						"--no-privileges", "--dbname=trial", PostgresPod.BACKUP_PATH)
				: commands.execute(timeout, "psql", "-X", "--set=ON_ERROR_STOP=on", "--single-transaction",
						"--dbname=trial", "--file=" + PostgresPod.BACKUP_PATH);
		if (result.code() != 0) {
			if (result.error().contains("No space left on device") || result.error().contains("Disk quota exceeded")
					|| result.error().contains("connection to server") || result.code() >= 125) {
				throw new IOException("Database restore could not complete");
			}
			throw new RestoreFailedException();
		}
	}

	@Override
	public List<CheckResult> check(TrialRun run, Duration timeout) throws IOException {
		return new PostgresChecks(this.client).run(run, timeout);
	}

	@Override
	public boolean cleanup(TrialRun run) throws IOException {
		RunStaging.remove(run);
		return new RunWorkspace(this.client).close(run);
	}

	private PodResource pod(TrialRun run) {
		return this.client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(PostgresPod.NAME);
	}

	private static String credential(Map<String, String> data, String key) {
		if (data == null || !data.containsKey(key)) {
			throw new IllegalStateException("Backup credential secret is incomplete");
		}
		return new String(Base64.getDecoder().decode(data.get(key)), StandardCharsets.UTF_8);
	}

	private static void requireSuccess(PodCommands.Result result) throws IOException {
		if (result.code() != 0) {
			throw new IOException("Could not recreate the trial database");
		}
	}

}

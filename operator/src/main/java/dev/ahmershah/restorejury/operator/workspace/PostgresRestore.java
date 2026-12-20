package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.operator.reconcile.RestoreRejectedException;
import dev.ahmershah.restorejury.operator.reconcile.TrialExecution;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.client.KubernetesClient;

public final class PostgresRestore implements TrialExecution {

	public static class RestoreFailedException extends RestoreRejectedException {

		public RestoreFailedException() {
			super("PostgreSQL rejected the backup");
		}

	}

	private final KubernetesClient client;

	private final DatabaseWorkspace workspace;

	public PostgresRestore(KubernetesClient client) {
		this.client = client;
		this.workspace = new DatabaseWorkspace(client, PostgresPod.NAME);
	}

	@Override
	public void prepare(TrialRun run, Duration timeout) {
		this.workspace.prepare(run, PostgresPod.manifest(run, RunWorkspace.namespaceName(run)), timeout);
	}

	@Override
	public void fetch(TrialRun run, Duration timeout) throws IOException {
		this.workspace.fetch(run, timeout);
	}

	void stage(TrialRun run, Path file, Duration timeout) throws IOException {
		this.workspace.stage(run, file, timeout);
	}

	@Override
	public void restore(TrialRun run, Duration timeout) throws IOException {
		var commands = this.workspace.commands(run);
		requireSuccess(commands.execute(timeout, "dropdb", "--if-exists", "--force", "trial"));
		requireSuccess(commands.execute(timeout, "createdb", "trial"));
		var archive = commands.execute(timeout, "pg_restore", "--list", DatabaseWorkspace.BACKUP_PATH);
		var result = archive.code() == 0
				? commands.execute(timeout, "pg_restore", "--exit-on-error", "--single-transaction", "--no-owner",
						"--no-privileges", "--dbname=trial", DatabaseWorkspace.BACKUP_PATH)
				: commands.execute(timeout, "psql", "-X", "--set=ON_ERROR_STOP=on", "--single-transaction",
						"--dbname=trial", "--file=" + DatabaseWorkspace.BACKUP_PATH);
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
	public Instant dataTimestamp(TrialRun run, Duration timeout) throws IOException {
		return new PostgresChecks(this.client).dataTimestamp(run, timeout);
	}

	@Override
	public boolean cleanup(TrialRun run) throws IOException {
		return this.workspace.cleanup(run);
	}

	private static void requireSuccess(PodCommands.Result result) throws IOException {
		if (result.code() != 0) {
			throw new IOException("Could not recreate the trial database");
		}
	}

}

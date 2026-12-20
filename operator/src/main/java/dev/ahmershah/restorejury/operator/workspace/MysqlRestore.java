package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.reconcile.RestoreRejectedException;
import dev.ahmershah.restorejury.operator.reconcile.TrialExecution;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.SqlCheck;
import io.fabric8.kubernetes.client.KubernetesClient;

public final class MysqlRestore implements TrialExecution {

	private static final String CLIENT = "mysql --no-defaults --protocol=SOCKET --socket=/var/run/mysqld/mysqld.sock "
			+ "--user=root --skip-password --binary-mode";

	private static final Pattern INFRASTRUCTURE_ERROR = Pattern.compile("ERROR (1021|1041|1114|2002|2006|2013)\\b");

	private static final Pattern SQLSTATE = Pattern.compile("ERROR \\d+ \\(([0-9A-Z]{5})\\)");

	private final DatabaseWorkspace workspace;

	public MysqlRestore(KubernetesClient client) {
		this.workspace = new DatabaseWorkspace(client, MysqlPod.NAME);
	}

	@Override
	public void prepare(TrialRun run, Duration timeout) {
		this.workspace.prepare(run, MysqlPod.manifest(run, RunWorkspace.namespaceName(run)), timeout);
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
		requireSuccess(commands.execute(timeout, "sh", "-ec",
				CLIENT + " --execute='DROP DATABASE IF EXISTS trial; CREATE DATABASE trial;'"));
		var result = commands.execute(timeout, "sh", "-ec",
				CLIENT + " --database=trial < " + DatabaseWorkspace.BACKUP_PATH);
		if (result.code() != 0) {
			if (result.code() >= 125 || INFRASTRUCTURE_ERROR.matcher(result.error()).find()) {
				throw new IOException("MySQL restore could not complete");
			}
			throw new RestoreRejectedException("MySQL rejected the backup");
		}
	}

	@Override
	public List<CheckResult> check(TrialRun run, Duration timeout) throws IOException {
		var commands = this.workspace.commands(run);
		requireSuccess(commands.execute(timeout, "mysql", "--no-defaults", "--socket=/var/run/mysqld/mysqld.sock",
				"--user=root", "--skip-password",
				"--execute=DROP USER IF EXISTS 'restorejury_check'@'localhost'; "
						+ "CREATE USER 'restorejury_check'@'localhost' IDENTIFIED BY ''; "
						+ "GRANT SELECT ON trial.* TO 'restorejury_check'@'localhost';"));
		List<CheckResult> results = new ArrayList<>();
		for (SqlCheck check : run.getSpec().trial().checks()) {
			long start = System.nanoTime();
			var result = query(commands, timeout, check.query());
			results.add(evaluate(check, result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
		}
		return List.copyOf(results);
	}

	@Override
	public Instant dataTimestamp(TrialRun run, Duration timeout) throws IOException {
		return DatabaseWorkspace
			.readTimestamp(query(this.workspace.commands(run), timeout, run.getSpec().trial().dataAgeQuery()));
	}

	private static PodCommands.Result query(PodCommands commands, Duration timeout, String sql) throws IOException {
		Duration checkTimeout = timeout.compareTo(Duration.ofSeconds(10)) < 0 ? timeout : Duration.ofSeconds(10);
		return commands.execute(checkTimeout, "mysql", "--no-defaults", "--socket=/var/run/mysqld/mysqld.sock",
				"--user=restorejury_check", "--skip-password", "--batch", "--raw", "--skip-column-names",
				"--binary-mode", "--database=trial", "--execute=SET SESSION MAX_EXECUTION_TIME=5000; "
						+ "START TRANSACTION READ ONLY; /* restorejury check */ " + sql);
	}

	static CheckResult evaluate(SqlCheck check, PodCommands.Result result, long duration) {
		if (result.code() != 0) {
			var matcher = SQLSTATE.matcher(result.error());
			String state = matcher.find() ? matcher.group(1) : "";
			if (state.startsWith("22") || state.startsWith("23") || state.equals("42S02") || state.equals("42S22")) {
				return new CheckResult(check.name(), Phase.Failed, "Restored data does not satisfy the check",
						duration);
			}
			return new CheckResult(check.name(), Phase.Error, "SQL check could not complete", duration);
		}
		String actual = result.output();
		if (actual.endsWith("\n")) {
			actual = actual.substring(0, actual.length() - 1);
		}
		return actual.equals(check.expected())
				? new CheckResult(check.name(), Phase.Passed, "Expected result matched", duration)
				: new CheckResult(check.name(), Phase.Failed, "Unexpected query result", duration);
	}

	@Override
	public boolean cleanup(TrialRun run) throws IOException {
		return this.workspace.cleanup(run);
	}

	private static void requireSuccess(PodCommands.Result result) throws IOException {
		if (result.code() != 0) {
			throw new IOException("Could not prepare the MySQL database or reader");
		}
	}

}

package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.SqlCheck;
import io.fabric8.kubernetes.client.KubernetesClient;

public final class PostgresChecks {

	private static final Pattern SQLSTATE = Pattern.compile("ERROR:\\s+([0-9A-Z]{5})");

	private static final String READER_SETUP = """
			DO $$
			BEGIN
				IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'restorejury_check') THEN
					EXECUTE 'DROP OWNED BY restorejury_check';
					EXECUTE 'DROP ROLE restorejury_check';
				END IF;
			END
			$$;
			CREATE ROLE restorejury_check LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS;
			ALTER ROLE restorejury_check SET default_transaction_read_only = on;
			ALTER ROLE restorejury_check SET statement_timeout = '5s';
			REVOKE ALL ON DATABASE trial FROM PUBLIC;
			GRANT CONNECT ON DATABASE trial TO restorejury_check;
			DO $$
			DECLARE
				schema_name text;
			BEGIN
				FOR schema_name IN
					SELECT nspname FROM pg_namespace
					WHERE nspname NOT LIKE 'pg\\_%' AND nspname <> 'information_schema'
				LOOP
					EXECUTE format('REVOKE ALL ON SCHEMA %I FROM PUBLIC', schema_name);
					EXECUTE format('REVOKE EXECUTE ON ALL ROUTINES IN SCHEMA %I FROM PUBLIC', schema_name);
					EXECUTE format('GRANT USAGE ON SCHEMA %I TO restorejury_check', schema_name);
					EXECUTE format('GRANT SELECT ON ALL TABLES IN SCHEMA %I TO restorejury_check', schema_name);
				END LOOP;
			END
			$$;
			""";

	private final KubernetesClient client;

	public PostgresChecks(KubernetesClient client) {
		this.client = client;
	}

	public List<CheckResult> run(TrialRun run, Duration timeout) throws IOException {
		var commands = commands(run);
		var setup = commands.execute(timeout, "psql", "-Xq", "--set=ON_ERROR_STOP=on", "--dbname=trial", "-c",
				READER_SETUP);
		if (setup.code() != 0) {
			throw new IOException("Could not configure the restricted database reader");
		}
		List<CheckResult> results = new ArrayList<>();
		for (SqlCheck check : run.getSpec().trial().checks()) {
			long started = System.nanoTime();
			var result = query(commands, timeout, check.query());
			results.add(evaluate(check, result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
		}
		return List.copyOf(results);
	}

	Instant dataTimestamp(TrialRun run, Duration timeout) throws IOException {
		return DatabaseWorkspace.readTimestamp(query(commands(run), timeout, run.getSpec().trial().dataAgeQuery()));
	}

	private PodCommands commands(TrialRun run) {
		return new PodCommands(
				this.client.pods().inNamespace(RunWorkspace.namespaceName(run)).withName(PostgresPod.NAME));
	}

	private static PodCommands.Result query(PodCommands commands, Duration timeout, String sql) throws IOException {
		Duration checkTimeout = timeout.compareTo(Duration.ofSeconds(10)) < 0 ? timeout : Duration.ofSeconds(10);
		return commands.execute(checkTimeout, "psql", "-XqAt", "--set=ON_ERROR_STOP=on", "--set=VERBOSITY=sqlstate",
				"--username=restorejury_check", "--dbname=trial", "-c", "/* restorejury check */ " + sql);
	}

	static CheckResult evaluate(SqlCheck check, PodCommands.Result result, long duration) {
		if (result.code() != 0) {
			var matcher = SQLSTATE.matcher(result.error());
			String state = matcher.find() ? matcher.group(1) : "";
			if (state.startsWith("22") || state.startsWith("23") || state.equals("42P01") || state.equals("42703")) {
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

}

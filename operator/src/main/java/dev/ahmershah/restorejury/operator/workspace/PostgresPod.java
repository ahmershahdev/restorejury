package dev.ahmershah.restorejury.operator.workspace;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;

final class PostgresPod {

	static final String NAME = "postgres";

	private PostgresPod() {
	}

	static Pod manifest(TrialRun run, String namespace) {
		String version = run.getSpec().trial().engineVersion();
		if (!version.matches("[1-9][0-9]?")) {
			throw new IllegalArgumentException("Invalid PostgreSQL major version");
		}
		return DatabasePod.manifest(run, namespace,
				new ContainerBuilder().withName(NAME)
					.withImage("postgres:" + version + "-bookworm")
					.withCommand("sh", "-ec", "initdb -D /data/pg --auth-local=peer --auth-host=reject; "
							+ "printf '%s\\n' 'restorejury postgres restorejury_check' >> /data/pg/pg_ident.conf; "
							+ "{ printf '%s\\n' 'local trial restorejury_check peer map=restorejury'; "
							+ "cat /data/pg/pg_hba.conf; } > /data/pg/pg_hba.new; "
							+ "mv /data/pg/pg_hba.new /data/pg/pg_hba.conf; "
							+ "exec postgres -D /data/pg -c listen_addresses='' -c unix_socket_directories=/tmp")
					.addNewEnv()
					.withName("PGHOST")
					.withValue("/tmp")
					.endEnv()
					.addNewEnv()
					.withName("PGUSER")
					.withValue("postgres")
					.endEnv()
					.withNewReadinessProbe()
					.withNewExec()
					.withCommand("pg_isready", "-d", "postgres")
					.endExec()
					.withPeriodSeconds(2)
					.endReadinessProbe()
					.build());
	}

}

package dev.ahmershah.restorejury.operator.workspace;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;

final class MysqlPod {

	static final String NAME = "mysql";

	private MysqlPod() {
	}

	static Pod manifest(TrialRun run, String namespace) {
		String version = run.getSpec().trial().engineVersion();
		if (!version.matches("[1-9][0-9]?\\.[0-9]{1,2}")) {
			throw new IllegalArgumentException("Invalid MySQL major.minor version");
		}
		return DatabasePod.manifest(run, namespace,
				new ContainerBuilder().withName(NAME)
					.withImage("mysql:" + version + "-oraclelinux9")
					.withCommand("sh", "-ec",
							"mkdir -p /data/mysql; mysqld --initialize-insecure --datadir=/data/mysql --tmpdir=/tmp "
									+ "--secure-file-priv=NULL --skip-log-bin; "
									+ "exec mysqld --datadir=/data/mysql --tmpdir=/tmp --socket=/tmp/mysql.sock "
									+ "--pid-file=/tmp/mysql.pid --skip-networking --mysqlx=OFF --skip-log-bin "
									+ "--secure-file-priv=NULL --local-infile=0")
					.withNewReadinessProbe()
					.withNewExec()
					.withCommand("mysqladmin", "--no-defaults", "--socket=/tmp/mysql.sock", "--user=root", "ping")
					.endExec()
					.withPeriodSeconds(2)
					.endReadinessProbe()
					.build());
	}

}

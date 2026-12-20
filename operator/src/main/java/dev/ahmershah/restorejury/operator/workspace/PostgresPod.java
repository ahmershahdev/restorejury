package dev.ahmershah.restorejury.operator.workspace;

import java.util.Map;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;

final class PostgresPod {

	static final String NAME = "postgres";

	static final String BACKUP_PATH = "/backup/backup.dump";

	private PostgresPod() {
	}

	static Pod manifest(TrialRun run, String namespace) {
		String version = run.getSpec().trial().engineVersion();
		if (!version.matches("[1-9][0-9]?")) {
			throw new IllegalArgumentException("Invalid PostgreSQL major version");
		}
		return new PodBuilder().withNewMetadata()
			.withName(NAME)
			.withNamespace(namespace)
			.addToLabels(RunWorkspace.RUN_UID, run.getMetadata().getUid())
			.endMetadata()
			.withNewSpec()
			.withRestartPolicy("Never")
			.withActiveDeadlineSeconds((long) run.getSpec().trial().timeLimitSeconds())
			.withAutomountServiceAccountToken(false)
			.withNewSecurityContext()
			.withRunAsNonRoot(true)
			.withRunAsUser(999L)
			.withRunAsGroup(999L)
			.withFsGroup(999L)
			.withNewSeccompProfile()
			.withType("RuntimeDefault")
			.endSeccompProfile()
			.endSecurityContext()
			.addNewContainer()
			.withName(NAME)
			.withImage("postgres:" + version + "-bookworm")
			.withCommand("sh", "-ec",
					"initdb -D /data/pg --auth-local=peer --auth-host=reject; "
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
			.withNewSecurityContext()
			.withAllowPrivilegeEscalation(false)
			.withReadOnlyRootFilesystem(true)
			.withNewCapabilities()
			.withDrop("ALL")
			.endCapabilities()
			.endSecurityContext()
			.withNewResources()
			.withLimits(Map.of("cpu", new Quantity("1"), "memory", new Quantity("1Gi"), "ephemeral-storage",
					new Quantity("3Gi")))
			.endResources()
			.withNewReadinessProbe()
			.withNewExec()
			.withCommand("pg_isready", "-d", "postgres")
			.endExec()
			.withPeriodSeconds(2)
			.endReadinessProbe()
			.addNewVolumeMount()
			.withName("data")
			.withMountPath("/data")
			.endVolumeMount()
			.addNewVolumeMount()
			.withName("tmp")
			.withMountPath("/tmp")
			.endVolumeMount()
			.addNewVolumeMount()
			.withName("backup")
			.withMountPath("/backup")
			.endVolumeMount()
			.endContainer()
			.addNewVolume()
			.withName("data")
			.withNewEmptyDir()
			.withSizeLimit(new Quantity("2Gi"))
			.endEmptyDir()
			.endVolume()
			.addNewVolume()
			.withName("tmp")
			.withNewEmptyDir()
			.withSizeLimit(new Quantity("64Mi"))
			.endEmptyDir()
			.endVolume()
			.addNewVolume()
			.withName("backup")
			.withNewPersistentVolumeClaim()
			.withClaimName(RunWorkspace.CLAIM_NAME)
			.endPersistentVolumeClaim()
			.endVolume()
			.endSpec()
			.build();
	}

}

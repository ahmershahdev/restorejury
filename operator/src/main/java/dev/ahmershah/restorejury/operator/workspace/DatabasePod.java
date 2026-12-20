package dev.ahmershah.restorejury.operator.workspace;

import java.util.Map;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Quantity;

final class DatabasePod {

	private DatabasePod() {
	}

	static Pod manifest(TrialRun run, String namespace, Container container) {
		return manifest(run, namespace, container, "/data", "/tmp");
	}

	static Pod manifest(TrialRun run, String namespace, Container container, String dataPath, String temporaryPath) {
		Container isolated = new ContainerBuilder(container).withNewSecurityContext()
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
			.addNewVolumeMount()
			.withName("data")
			.withMountPath(dataPath)
			.endVolumeMount()
			.addNewVolumeMount()
			.withName("tmp")
			.withMountPath(temporaryPath)
			.endVolumeMount()
			.addNewVolumeMount()
			.withName("backup")
			.withMountPath("/backup")
			.endVolumeMount()
			.build();
		return new PodBuilder().withNewMetadata()
			.withName(container.getName())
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
			.withContainers(isolated)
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

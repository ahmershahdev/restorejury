package dev.ahmershah.restorejury.operator.workspace;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ResourceQuota;
import io.fabric8.kubernetes.api.model.ResourceQuotaBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.Resource;

public final class RunWorkspace {

	public static final String RUN_UID = "restorejury.ahmershah.dev/run-uid";

	public static final String CLAIM_NAME = "backup";

	private static final String DENY_POLICY = "default-deny";

	private final KubernetesClient client;

	public RunWorkspace(KubernetesClient client) {
		this.client = client;
	}

	public static String namespaceName(TrialRun run) {
		return "restorejury-" + UUID.fromString(run.getMetadata().getUid());
	}

	public String open(TrialRun run) {
		String namespace = namespaceName(run);
		String uid = run.getMetadata().getUid();
		Namespace desired = new NamespaceBuilder().withNewMetadata()
			.withName(namespace)
			.addToLabels(RUN_UID, uid)
			.addToLabels("pod-security.kubernetes.io/enforce", "restricted")
			.endMetadata()
			.build();
		Namespace actual = createIfAbsent(this.client.resource(desired));
		if (!uid.equals(actual.getMetadata().getLabels().get(RUN_UID))
				|| !"restricted".equals(actual.getMetadata().getLabels().get("pod-security.kubernetes.io/enforce"))
				|| actual.getMetadata().getDeletionTimestamp() != null) {
			throw new IllegalStateException("Run namespace is not owned, restricted and active");
		}
		NetworkPolicy policy = new NetworkPolicyBuilder().withNewMetadata()
			.withNamespace(namespace)
			.withName(DENY_POLICY)
			.endMetadata()
			.withNewSpec()
			.withNewPodSelector()
			.endPodSelector()
			.withPolicyTypes("Ingress", "Egress")
			.endSpec()
			.build();
		NetworkPolicy existing = createIfAbsent(this.client.resource(policy));
		var spec = existing.getSpec();
		if (!Set.copyOf(spec.getPolicyTypes()).equals(Set.of("Ingress", "Egress"))
				|| !spec.getPodSelector().getMatchLabels().isEmpty()
				|| !spec.getPodSelector().getMatchExpressions().isEmpty() || !spec.getIngress().isEmpty()
				|| !spec.getEgress().isEmpty()) {
			throw new IllegalStateException("Run namespace default-deny policy is invalid");
		}
		ResourceQuota quota = new ResourceQuotaBuilder().withNewMetadata()
			.withName("trial-limits")
			.withNamespace(namespace)
			.endMetadata()
			.withNewSpec()
			.withHard(Map.of("pods", new Quantity("3"), "limits.cpu", new Quantity("2"), "limits.memory",
					new Quantity("2Gi"), "limits.ephemeral-storage", new Quantity("4Gi"), "requests.storage",
					new Quantity("2Gi"), "persistentvolumeclaims", new Quantity("1")))
			.endSpec()
			.build();
		ResourceQuota existingQuota = createIfAbsent(this.client.resource(quota));
		if (!quota.getSpec().getHard().equals(existingQuota.getSpec().getHard())) {
			throw new IllegalStateException("Run namespace resource limits are invalid");
		}
		createIfAbsent(this.client.resource(new PersistentVolumeClaimBuilder().withNewMetadata()
			.withName(CLAIM_NAME)
			.withNamespace(namespace)
			.endMetadata()
			.withNewSpec()
			.withAccessModes("ReadWriteOnce")
			.withNewResources()
			.withRequests(Map.of("storage", new Quantity("2Gi")))
			.endResources()
			.endSpec()
			.build()));
		return namespace;
	}

	public boolean close(TrialRun run) {
		var resource = this.client.namespaces().withName(namespaceName(run));
		Namespace actual = resource.get();
		if (actual == null) {
			return true;
		}
		if (!run.getMetadata().getUid().equals(actual.getMetadata().getLabels().get(RUN_UID))) {
			throw new IllegalStateException("Refusing to delete an unowned namespace");
		}
		if (actual.getMetadata().getDeletionTimestamp() == null) {
			this.client.resource(actual).lockResourceVersion(actual.getMetadata().getResourceVersion()).delete();
		}
		return resource.get() == null;
	}

	static <T extends HasMetadata> T createIfAbsent(Resource<T> resource) {
		try {
			return resource.create();
		}
		catch (KubernetesClientException ex) {
			if (ex.getCode() != 409) {
				throw ex;
			}
			return resource.require();
		}
	}

}

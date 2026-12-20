package dev.ahmershah.restorejury.operator.workspace;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnableKubernetesMockClient(crud = true, https = false)
class RunWorkspaceTests {

	KubernetesClient client;

	@Test
	void createsAnIsolatedWorkspacePerRun() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		var actual = this.client.namespaces().withName(namespace).require();
		assertEquals(run.getMetadata().getUid(), actual.getMetadata().getLabels().get(RunWorkspace.RUN_UID));
		assertEquals("restricted", actual.getMetadata().getLabels().get("pod-security.kubernetes.io/enforce"));
		var policy = this.client.network()
			.v1()
			.networkPolicies()
			.inNamespace(namespace)
			.withName("default-deny")
			.require()
			.getSpec();
		assertEquals(Set.of("Ingress", "Egress"), Set.copyOf(policy.getPolicyTypes()));
		assertTrue(policy.getEgress().isEmpty());
		assertTrue(policy.getIngress().isEmpty());
		assertTrue(policy.getPodSelector().getMatchLabels().isEmpty());
		assertNotNull(this.client.resourceQuotas().inNamespace(namespace).withName("trial-limits").get());
		assertNotNull(
				this.client.persistentVolumeClaims().inNamespace(namespace).withName(RunWorkspace.CLAIM_NAME).get());
		assertEquals(namespace, workspace.open(run));
		assertNotEquals(namespace, workspace.open(run()));
	}

	@Test
	void rejectsAnUnownedNamespace() {
		TrialRun run = run();
		String namespace = RunWorkspace.namespaceName(run);
		this.client.resource(new NamespaceBuilder().withNewMetadata().withName(namespace).endMetadata().build())
			.create();
		assertThrows(IllegalStateException.class, () -> new RunWorkspace(this.client).open(run));
		assertThrows(IllegalStateException.class, () -> new RunWorkspace(this.client).close(run));
		assertNotNull(this.client.namespaces().withName(namespace).get());
		assertTrue(this.client.network().v1().networkPolicies().inNamespace(namespace).list().getItems().isEmpty());
	}

	@Test
	void deletesOnlyTheRunWorkspaceAndCanRepeatCleanup() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		workspace.open(run);
		TrialRun other = run();
		String otherNamespace = workspace.open(other);
		assertTrue(workspace.close(run));
		assertTrue(workspace.close(run));
		assertNotNull(this.client.namespaces().withName(otherNamespace).get());
	}

	@Test
	void rejectsANamespaceWithAnAlteredDenyPolicy() {
		TrialRun run = run();
		RunWorkspace workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		this.client.network().v1().networkPolicies().inNamespace(namespace).withName("default-deny").edit(policy -> {
			policy.getSpec().setPolicyTypes(List.of("Ingress"));
			return policy;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
	}

	@Test
	void rejectsAlteredNamespaceSecurityAndResourceQuota() {
		TrialRun run = run();
		var workspace = new RunWorkspace(this.client);
		String namespace = workspace.open(run);
		this.client.resourceQuotas().inNamespace(namespace).withName("trial-limits").edit(quota -> {
			quota.getSpec().getHard().put("pods", new Quantity("10"));
			return quota;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
		this.client.namespaces().withName(namespace).edit(value -> {
			value.getMetadata().getLabels().put("pod-security.kubernetes.io/enforce", "baseline");
			return value;
		});
		assertThrows(IllegalStateException.class, () -> workspace.open(run));
	}

	private TrialRun run() {
		TrialRun run = new TrialRun();
		run.getMetadata().setName("trial");
		run.getMetadata().setUid(UUID.randomUUID().toString());
		return run;
	}

}

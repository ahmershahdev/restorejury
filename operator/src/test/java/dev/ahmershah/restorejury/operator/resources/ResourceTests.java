package dev.ahmershah.restorejury.operator.resources;

import java.util.List;

import dev.ahmershah.restorejury.core.Phase;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ResourceTests {

	private final KubernetesSerialization serialization = new KubernetesSerialization();

	private final TrialSpec trialSpec = new TrialSpec(
			new TrialSpec.BackupSource("backups", "test.dump", "a".repeat(64), "us-east-1", null, "backup-reader"),
			TrialSpec.Engine.PostgreSQL, "18", null, List.of(new TrialSpec.SqlCheck("count", "SELECT 1", "1")), 300);

	@Test
	void roundTripsTrial() {
		RestoreTrial original = new RestoreTrial();
		original.getMetadata().setName("example");
		original.setSpec(this.trialSpec);
		original.setStatus(new RestoreTrial.Status("run-1", Phase.Passed, 1L));
		RestoreTrial resource = this.serialization.unmarshal(this.serialization.asJson(original), RestoreTrial.class);
		assertEquals("restorejury.ahmershah.dev/v1alpha1", resource.getApiVersion());
		assertEquals("RestoreTrial", resource.getKind());
		assertEquals(this.trialSpec, resource.getSpec());
		assertEquals(original.getStatus(), resource.getStatus());
	}

	@Test
	void roundTripsRunAndPreservesVerdictDistinction() {
		TrialRun original = new TrialRun();
		original.getMetadata().setName("run-1");
		original.setSpec(new TrialRun.Spec("example", "example-uid", 1L, this.trialSpec));
		original.setStatus(new TrialRun.Status(Phase.Failed, "check failed", null, null));
		TrialRun resource = this.serialization.unmarshal(this.serialization.asJson(original), TrialRun.class);
		assertEquals("TrialRun", resource.getKind());
		assertEquals(original.getSpec(), resource.getSpec());
		assertEquals(original.getStatus(), resource.getStatus());
		assertNotEquals(Phase.Error, resource.getStatus().phase());
	}

}

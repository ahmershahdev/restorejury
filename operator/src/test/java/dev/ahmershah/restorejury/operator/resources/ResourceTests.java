package dev.ahmershah.restorejury.operator.resources;

import java.util.List;
import java.util.Map;

import dev.ahmershah.restorejury.core.Phase;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

	@Test
	void normalizesOlderResourceSnapshotsAndActivePhases() {
		var status = new TrialRun.Status(Phase.Restoring, "Restoring", null, null, null, null, null, null, null);
		assertEquals(List.of(), status.checks());
		assertEquals(Map.of(), status.phaseDurationsMillis());
		assertEquals(List.of(), status.events());
		assertFalse(status.evidencePublished());
		assertEquals(List.of(), new TrialRun.Status(Phase.Passed, "fixture", null, null, Phase.Passed, null, null,
				Map.of(), null, true, null)
			.events());
		assertTrue(
				new TrialRun.Status(Phase.Passed, "fixture", null, null, Phase.Passed, null, null, Map.of(), null, true)
					.evidencePublished());
		assertNull(new TrialRun.Status(null, "fixture", null, null).verdict());
		assertNull(new TrialRun.Status(Phase.Fetching, "fixture", null, null).verdict());
		var defaults = new TrialSpec(this.trialSpec.source(), TrialSpec.Engine.MySQL, "8.4", null, null, 300);
		assertEquals(List.of(), defaults.checks());
		assertEquals("UTC", defaults.timeZone());
		assertEquals(TrialSpec.ConcurrencyPolicy.Forbid, defaults.concurrencyPolicy());
	}

}

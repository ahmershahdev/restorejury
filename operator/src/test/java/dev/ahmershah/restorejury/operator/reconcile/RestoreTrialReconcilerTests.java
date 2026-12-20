package dev.ahmershah.restorejury.operator.reconcile;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.RestoreTrial;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.ConcurrencyPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@EnableKubernetesMockClient(crud = true, https = false)
class RestoreTrialReconcilerTests {

	KubernetesClient client;

	@Test
	void schedulesInTheConfiguredTimeZoneAndCoalescesMissedTicks() {
		RestoreTrial trial = trial("0 9 * * *", "Asia/Karachi", ConcurrencyPolicy.Forbid);
		reconcile(trial, "2026-12-20T03:45:00Z");
		assertEquals("2026-12-20T04:00:00Z", trial.getStatus().nextScheduledAt());
		assertEquals(0, runs().size());
		var beforeRun = trial.getStatus();
		reconcile(trial, "2026-12-22T05:00:00Z");
		assertEquals(1, runs().size());
		assertEquals("2026-12-23T04:00:00Z", trial.getStatus().nextScheduledAt());
		String name = trial.getStatus().lastRunName();
		trial.setStatus(beforeRun);
		reconcile(trial, "2026-12-22T05:00:01Z");
		assertEquals(1, runs().size());
		assertEquals(name, trial.getStatus().lastRunName());
	}

	@Test
	void forbidsOverlapUntilEarlierRunHasFinishedCleanup() {
		RestoreTrial trial = trial("* * * * *", "UTC", ConcurrencyPolicy.Forbid);
		reconcile(trial, "2026-12-20T04:00:00Z");
		reconcile(trial, "2026-12-20T04:01:00Z");
		String first = trial.getStatus().lastRunName();
		reconcile(trial, "2026-12-20T04:02:00Z");
		assertEquals(first, trial.getStatus().lastRunName());
		assertEquals(1, runs().size());
		var run = runs().getFirst();
		run.setStatus(new TrialRun.Status(Phase.Passed, "matched", null, null));
		this.client.resource(run).updateStatus();
		reconcile(trial, "2026-12-20T04:03:00Z");
		assertEquals(2, runs().size());
	}

	@Test
	void allowsConcurrentRunsWhenRequested() {
		RestoreTrial trial = trial("* * * * *", "UTC", ConcurrencyPolicy.Allow);
		reconcile(trial, "2026-12-20T04:00:00Z");
		reconcile(trial, "2026-12-20T04:01:00Z");
		reconcile(trial, "2026-12-20T04:02:00Z");
		assertEquals(2, runs().size());
	}

	@Test
	void exposesInvalidSchedulesWithoutCreatingAVerdict() {
		for (RestoreTrial trial : List.of(trial("wrong", "UTC", ConcurrencyPolicy.Forbid),
				trial("* * * * *", "Invalid/Zone", ConcurrencyPolicy.Forbid),
				trial("0 0 31 2 *", "UTC", ConcurrencyPolicy.Forbid))) {
			reconcile(trial, "2026-12-20T04:00:00Z");
			assertNotNull(trial.getStatus().scheduleError());
			assertNull(trial.getStatus().lastPhase());
			assertNull(trial.getStatus().nextScheduledAt());
		}
		assertEquals(0, runs().size());
	}

	@Test
	void defersNewGenerationUntilPriorOneShotRunFinishesAndRetainsTerminalStatus() {
		var trial = trial(null, "UTC", ConcurrencyPolicy.Forbid);
		reconcile(trial, "2026-12-20T04:00:00Z");
		String first = trial.getStatus().lastRunName();
		assertEquals(Phase.Pending, trial.getStatus().lastPhase());
		trial.getMetadata().setGeneration(2L);
		reconcile(trial, "2026-12-20T04:00:01Z");
		assertEquals(first, trial.getStatus().lastRunName());
		assertEquals(1, runs().size());
		var completed = runs().getFirst();
		completed.setStatus(new TrialRun.Status(Phase.Error, "complete", null, null));
		this.client.resource(completed).updateStatus();
		reconcile(trial, "2026-12-20T04:00:02Z");
		assertEquals(2, runs().size());
		var second = this.client.resources(TrialRun.class)
			.inNamespace("default")
			.withName(trial.getStatus().lastRunName())
			.require();
		second.setStatus(new TrialRun.Status(Phase.Passed, "complete", null, null));
		this.client.resource(second).updateStatus();
		reconcile(trial, "2026-12-20T04:00:03Z");
		var status = trial.getStatus();
		assertEquals(Phase.Passed, status.lastPhase());
		this.client.resource(second).delete();
		reconcile(trial, "2026-12-20T04:00:04Z");
		assertEquals(status, trial.getStatus());
		assertEquals(1, runs().size());
	}

	@Test
	void preservesOnlyTerminalVerdictsOfMissingScheduledRuns() {
		var trial = trial("* * * * *", "UTC", ConcurrencyPolicy.Forbid);
		for (Phase phase : new Phase[] { null, Phase.Fetching, Phase.Passed }) {
			trial.setStatus(new RestoreTrial.Status("missing", phase, 1L));
			reconcile(trial, "2026-12-20T04:00:30Z");
			assertEquals(phase == Phase.Passed ? Phase.Passed : null, trial.getStatus().lastPhase());
			assertEquals("2026-12-20T04:01:00Z", trial.getStatus().nextScheduledAt());
		}
	}

	@Test
	void rejectsExistingRunWithDifferentTrialSnapshotOrOwner() {
		var trial = trial(null, "UTC", ConcurrencyPolicy.Allow);
		reconcile(trial, "2026-12-20T04:00:00Z");
		var resource = this.client.resources(TrialRun.class)
			.inNamespace("default")
			.withName(trial.getStatus().lastRunName());
		var original = resource.require();
		var spec = original.getSpec();
		for (var incorrect : List.of(new TrialRun.Spec(spec.trialName(), "different-uid", 1, spec.trial()),
				new TrialRun.Spec(spec.trialName(), spec.trialUid(), 2, spec.trial()),
				new TrialRun.Spec("different-trial", spec.trialUid(), 1, spec.trial()),
				new TrialRun.Spec(spec.trialName(), spec.trialUid(), 1,
						trial("* * * * *", "UTC", ConcurrencyPolicy.Allow).getSpec()))) {
			resource.edit(run -> {
				run.setSpec(incorrect);
				return run;
			});
			assertThrows(IllegalStateException.class, () -> reconcile(trial, "2026-12-20T04:00:01Z"));
		}
		resource.edit(run -> {
			run.setSpec(spec);
			run.getMetadata().getOwnerReferences().getFirst().setController(false);
			return run;
		});
		assertThrows(IllegalStateException.class, () -> reconcile(trial, "2026-12-20T04:00:01Z"));
		assertEquals(1, runs().size());
	}

	private void reconcile(RestoreTrial trial, String instant) {
		new RestoreTrialReconciler(this.client, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC)).reconcile(trial,
				null);
	}

	private List<TrialRun> runs() {
		return this.client.resources(TrialRun.class).inNamespace("default").list().getItems();
	}

	private static RestoreTrial trial(String schedule, String zone, ConcurrencyPolicy policy) {
		RestoreTrial trial = new RestoreTrial();
		trial.getMetadata().setUid(UUID.randomUUID().toString());
		trial.getMetadata().setNamespace("default");
		trial.getMetadata().setName("scheduled");
		trial.getMetadata().setGeneration(1L);
		trial.setSpec(new TrialSpec(
				new TrialSpec.BackupSource("backups", "test.dump", "a".repeat(64), "us-east-1", null, "reader"),
				TrialSpec.Engine.PostgreSQL, "18", schedule, List.of(new TrialSpec.SqlCheck("count", "SELECT 1", "1")),
				300, zone, policy));
		return trial;
	}

}

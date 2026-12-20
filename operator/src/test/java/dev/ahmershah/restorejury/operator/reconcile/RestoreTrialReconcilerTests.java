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
				trial("* * * * *", "Invalid/Zone", ConcurrencyPolicy.Forbid))) {
			reconcile(trial, "2026-12-20T04:00:00Z");
			assertNotNull(trial.getStatus().scheduleError());
			assertNull(trial.getStatus().lastPhase());
			assertNull(trial.getStatus().nextScheduledAt());
		}
		assertEquals(0, runs().size());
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

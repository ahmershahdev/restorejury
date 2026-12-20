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
import io.fabric8.kubernetes.api.model.KubernetesResourceList;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NamespaceableResource;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RestoreTrialRaceTests {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC);

	@Test
	void recoversBothCreateRacesAndPropagatesOtherKubernetesFailures() {
		var trial = trial(null);
		var run = ownedRun(trial);
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(null, run);
		new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertEquals(run.getMetadata().getName(), trial.getStatus().lastRunName());
		assertEquals(Phase.Pending, trial.getStatus().lastPhase());
		for (int code : List.of(403, 409)) {
			trial.setStatus(null);
			var race = operations(run);
			when(race.resource().get()).thenReturn(null);
			when(race.creation().create()).thenThrow(new KubernetesClientException("fixture", code, null));
			if (code == 409) {
				new RestoreTrialReconciler(race.client(), CLOCK).reconcile(trial, null);
				assertEquals(run.getMetadata().getName(), trial.getStatus().lastRunName());
			}
			else {
				assertEquals(403,
						assertThrows(KubernetesClientException.class,
								() -> new RestoreTrialReconciler(race.client(), CLOCK).reconcile(trial, null))
							.getCode());
			}
		}
	}

	@Test
	void rejectsAStoredRunWithTheWrongControllerUid() {
		var trial = trial(null);
		var run = ownedRun(trial);
		run.getMetadata().getOwnerReferences().getFirst().setUid("unrelated");
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(run);
		assertThrows(IllegalStateException.class,
				() -> new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null));
	}

	@Test
	void resumesOneShotWithIncompleteObservedStatus() {
		var trial = trial(null);
		trial.setStatus(new RestoreTrial.Status(null, null, 1L));
		var run = ownedRun(trial);
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(run);
		new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertEquals(Phase.Pending, trial.getStatus().lastPhase());
	}

	@Test
	void recordsNoFutureOccurrenceAfterProcessingStoredSchedule() {
		var trial = trial("0 0 31 2 *");
		trial.setStatus(new RestoreTrial.Status(null, null, 1L, CLOCK.instant().toString(), null));
		var run = ownedRun(trial);
		run.getMetadata().setName(run.getMetadata().getName() + "-" + CLOCK.instant().getEpochSecond());
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(run);
		new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertEquals("Cron expression has no future occurrence", trial.getStatus().scheduleError());
		assertEquals(Phase.Pending, trial.getStatus().lastPhase());
	}

	@Test
	void keepsSubTwoSecondScheduleDelayAndRecomputesAfterGenerationChanges() {
		var trial = trial("* * * * *");
		var run = ownedRun(trial);
		trial.setStatus(
				new RestoreTrial.Status(run.getMetadata().getName(), Phase.Pending, 1L, "2026-12-20T00:00:01Z", null));
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(run);
		var control = new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertTrue(control.isNoUpdate());
		assertEquals(1000L, control.getScheduleDelay().orElseThrow());
		trial.getMetadata().setGeneration(2L);
		new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertEquals("2026-12-20T00:01:00Z", trial.getStatus().nextScheduledAt());
		assertEquals(2L, trial.getStatus().observedGeneration());
	}

	@Test
	void doesNotReadVerdictFromAnUnownedPriorRun() {
		var trial = trial("* * * * *");
		var run = ownedRun(trial);
		run.getMetadata().getOwnerReferences().getFirst().setController(false);
		trial.setStatus(
				new RestoreTrial.Status(run.getMetadata().getName(), Phase.Passed, 1L, "2026-12-20T00:01:00Z", null));
		var lookup = operations(run);
		when(lookup.resource().get()).thenReturn(run);
		new RestoreTrialReconciler(lookup.client(), CLOCK).reconcile(trial, null);
		assertEquals(Phase.Passed, trial.getStatus().lastPhase());
	}

	@SuppressWarnings("unchecked")
	private static Lookup operations(TrialRun run) {
		KubernetesClient client = mock(KubernetesClient.class);
		MixedOperation<TrialRun, KubernetesResourceList<TrialRun>, Resource<TrialRun>> all = mock(MixedOperation.class);
		NonNamespaceOperation<TrialRun, KubernetesResourceList<TrialRun>, Resource<TrialRun>> namespaced = mock(
				NonNamespaceOperation.class);
		Resource<TrialRun> resource = mock(Resource.class);
		NamespaceableResource<TrialRun> creation = mock(NamespaceableResource.class);
		when(client.resources(TrialRun.class)).thenReturn(all);
		when(all.inNamespace("default")).thenReturn(namespaced);
		when(namespaced.withName(anyString())).thenReturn(resource);
		when(client.resource(any(TrialRun.class))).thenReturn(creation);
		when(resource.require()).thenReturn(run);
		return new Lookup(client, resource, creation);
	}

	private static RestoreTrial trial(String schedule) {
		var trial = new RestoreTrial();
		trial.getMetadata().setUid(UUID.randomUUID().toString());
		trial.getMetadata().setNamespace("default");
		trial.getMetadata().setName("trial");
		trial.getMetadata().setGeneration(1L);
		trial.setSpec(new TrialSpec(null, TrialSpec.Engine.PostgreSQL, "18", schedule, List.of(), 300, "UTC",
				TrialSpec.ConcurrencyPolicy.Allow));
		return trial;
	}

	private static TrialRun ownedRun(RestoreTrial trial) {
		var run = new TrialRun();
		run.getMetadata().setName("trial-" + trial.getMetadata().getUid() + "-1");
		run.getMetadata()
			.setOwnerReferences(List
				.of(new OwnerReferenceBuilder().withUid(trial.getMetadata().getUid()).withController(true).build()));
		run.setSpec(new TrialRun.Spec("trial", trial.getMetadata().getUid(), 1, trial.getSpec()));
		run.setStatus(new TrialRun.Status(null, "legacy", null, null));
		return run;
	}

	private record Lookup(KubernetesClient client, Resource<TrialRun> resource,
			NamespaceableResource<TrialRun> creation) {
	}

}

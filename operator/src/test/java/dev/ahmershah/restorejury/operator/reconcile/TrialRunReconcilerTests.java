package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import dev.ahmershah.restorejury.operator.backup.BackupIntegrityException;
import dev.ahmershah.restorejury.operator.evidence.EvidencePublisher;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrialRunReconcilerTests {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC);

	private final Execution execution = new Execution();

	private final TrialRunReconciler reconciler = new TrialRunReconciler(this.execution, CLOCK);

	@Test
	void persistsEachPhaseAndCheckVerdict() {
		TrialRun run = run();
		reconcile(run, Phase.Pending);
		reconcile(run, Phase.Fetching);
		reconcile(run, Phase.Restoring);
		reconcile(run, Phase.Checking);
		reconcile(run, Phase.Cleaning);
		assertEquals(Phase.Passed, run.getStatus().verdict());
		assertEquals(this.execution.checks, run.getStatus().checks());
		assertEquals(List.of("prepare", "fetch", "restore", "check"), this.execution.actions);
		reconcile(run, Phase.Passed);
		assertTrue(this.reconciler.reconcile(run, null).isNoUpdate());
	}

	@Test
	void checksumFailureAndInfrastructureErrorHaveDifferentVerdicts() {
		this.execution.failure = new BackupIntegrityException();
		TrialRun corrupt = run();
		reconcile(corrupt, Phase.Pending);
		reconcile(corrupt, Phase.Fetching);
		reconcile(corrupt, Phase.Cleaning);
		assertEquals(Phase.Failed, corrupt.getStatus().verdict());
		reconcile(corrupt, Phase.Failed);
		this.execution.failure = new IOException("storage unavailable");
		TrialRun unavailable = run();
		reconcile(unavailable, Phase.Pending);
		reconcile(unavailable, Phase.Fetching);
		reconcile(unavailable, Phase.Cleaning);
		assertEquals(Phase.Error, unavailable.getStatus().verdict());
		reconcile(unavailable, Phase.Error);
	}

	@Test
	void expiredRunDoesNotStartWork() {
		TrialRun run = run();
		run.setStatus(new TrialRun.Status(Phase.Fetching, "fetching", "2026-12-19T23:00:00Z", null));
		reconcile(run, Phase.Cleaning);
		assertEquals(Phase.Error, run.getStatus().verdict());
		assertTrue(this.execution.actions.isEmpty());
	}

	@Test
	void retainsPhaseTimingsAndDataAgeAcrossReconcilerRestarts() {
		TrialRun run = run();
		var trial = new TrialSpec(null, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300, null, null,
				"SELECT 1");
		run.setSpec(new TrialRun.Spec("fixture", "uid", 1, trial));
		for (int step = 0; step < 6; step++) {
			Clock clock = Clock.offset(CLOCK, Duration.ofSeconds(step * 2L));
			new TrialRunReconciler(this.execution, clock).reconcile(run, null);
		}
		assertEquals(Phase.Passed, run.getStatus().phase());
		assertEquals(
				Map.of("Pending", 2000L, "Fetching", 2000L, "Restoring", 2000L, "Checking", 2000L, "Cleaning", 2000L),
				run.getStatus().phaseDurationsMillis());
		assertEquals(new TrialRun.DataAge(CLOCK.instant().minusSeconds(60).toString(), 68L), run.getStatus().dataAge());
		assertEquals(
				List.of(Phase.Pending, Phase.Fetching, Phase.Restoring, Phase.Checking, Phase.Cleaning, Phase.Passed),
				run.getStatus().events().stream().map(RunEvidence.Event::phase).toList());
		assertEquals(CLOCK.instant().plusSeconds(10).toString(), run.getStatus().events().getLast().occurredAt());
	}

	@Test
	void failedDataAgeQueryPreservesCheckEvidence() {
		TrialRun run = run();
		var trial = new TrialSpec(null, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300, null, null,
				"SELECT 1");
		run.setSpec(new TrialRun.Spec("fixture", "uid", 1, trial));
		this.execution.newest = CLOCK.instant().plusSeconds(1);
		run.setStatus(new TrialRun.Status(Phase.Checking, "checking", CLOCK.instant().toString(), null));
		reconcile(run, Phase.Cleaning);
		assertEquals(Phase.Error, run.getStatus().verdict());
		assertEquals(this.execution.checks, run.getStatus().checks());
	}

	@Test
	void resumesCleaningAfterRestartAndRetainsFinalizerUntilDone() {
		TrialRun run = run();
		run.setStatus(new TrialRun.Status(Phase.Cleaning, "All checks passed", CLOCK.instant().toString(), null,
				Phase.Passed, this.execution.checks));
		this.execution.cleanupReady = false;
		assertTrue(this.reconciler.reconcile(run, null).isNoUpdate());
		assertEquals(Phase.Cleaning, run.getStatus().phase());
		assertFalse(this.reconciler.cleanup(run, null).isRemoveFinalizer());
		this.execution.cleanupReady = true;
		reconcile(run, Phase.Passed);
		assertEquals(CLOCK.instant().toString(), run.getStatus().finishedAt());
		assertTrue(this.reconciler.cleanup(run, null).isRemoveFinalizer());
	}

	@Test
	void persistsIdenticalEvidenceAcrossPublicationRetry() {
		TrialRun run = run();
		run.setStatus(new TrialRun.Status(Phase.Cleaning, "All checks passed", CLOCK.instant().toString(), null,
				Phase.Passed, this.execution.checks));
		List<RunEvidence> attempts = new ArrayList<>();
		EvidencePublisher publisher = evidence -> {
			attempts.add(evidence);
			if (attempts.size() == 1) {
				throw new IOException("Response lost");
			}
		};
		var reconciler = new TrialRunReconciler(ignored -> this.execution, CLOCK, publisher);
		assertTrue(reconciler.reconcile(run, null).isPatchStatus());
		assertEquals(Phase.Cleaning, run.getStatus().phase());
		assertEquals(CLOCK.instant().toString(), run.getStatus().finishedAt());
		assertTrue(reconciler.reconcile(run, null).isNoUpdate());
		assertFalse(run.getStatus().evidencePublished());
		var restarted = new TrialRunReconciler(ignored -> this.execution, Clock.offset(CLOCK, Duration.ofSeconds(20)),
				publisher);
		assertTrue(restarted.reconcile(run, null).isPatchStatus());
		assertEquals(Phase.Passed, run.getStatus().phase());
		assertTrue(run.getStatus().evidencePublished());
		assertEquals(attempts.getFirst(), attempts.getLast());
		assertEquals(List.of(new RunEvidence.Event(CLOCK.instant().toString(), Phase.Passed, "All checks passed")),
				attempts.getFirst().events());
		assertEquals(List.of("cleanup"), this.execution.actions);
	}

	@Test
	void publishesPreexistingTerminalRunWhenStoreIsEnabled() {
		TrialRun run = run();
		run.setStatus(
				new TrialRun.Status(Phase.Error, "fixture", CLOCK.instant().toString(), CLOCK.instant().toString()));
		List<RunEvidence> published = new ArrayList<>();
		var reconciler = new TrialRunReconciler(ignored -> this.execution, CLOCK, published::add);
		assertTrue(reconciler.reconcile(run, null).isPatchStatus());
		assertTrue(run.getStatus().evidencePublished());
		assertTrue(reconciler.reconcile(run, null).isNoUpdate());
		assertEquals(1, published.size());
	}

	@Test
	void retainsFinalizerUntilCompletedEvidenceIsAcknowledged() {
		TrialRun run = run();
		run.setStatus(new TrialRun.Status(Phase.Cleaning, "fixture", CLOCK.instant().toString(),
				CLOCK.instant().toString(), Phase.Passed, this.execution.checks));
		var unavailable = new TrialRunReconciler(ignored -> this.execution, CLOCK, evidence -> {
			throw new IOException("Store unavailable");
		});
		assertFalse(unavailable.cleanup(run, null).isRemoveFinalizer());
		List<RunEvidence> published = new ArrayList<>();
		var recovered = new TrialRunReconciler(ignored -> this.execution, CLOCK, published::add);
		assertTrue(recovered.cleanup(run, null).isRemoveFinalizer());
		assertEquals(1, published.size());
	}

	@Test
	void recoversLegacyStatusAndKeepsFinalizerOnCleanupException() {
		TrialRun run = run();
		run.setStatus(new TrialRun.Status(null, "legacy", null, null));
		reconcile(run, Phase.Pending);
		run.setStatus(new TrialRun.Status(Phase.Fetching, "fetching", null, null));
		reconcile(run, Phase.Restoring);
		run.setStatus(new TrialRun.Status(Phase.Cleaning, "interrupted", null, null));
		this.execution.cleanupFailure = true;
		assertTrue(this.reconciler.reconcile(run, null).isNoUpdate());
		assertFalse(this.reconciler.cleanup(run, null).isRemoveFinalizer());
		this.execution.cleanupFailure = false;
		reconcile(run, Phase.Error);
		assertEquals(Phase.Error, run.getStatus().verdict());
	}

	@Test
	void rejectsWorkAtExactDeadlineAndPublishesLegacyTerminalEvidence() {
		TrialRun expired = run();
		expired.setStatus(
				new TrialRun.Status(Phase.Fetching, "fetching", CLOCK.instant().minusSeconds(300).toString(), null));
		reconcile(expired, Phase.Cleaning);
		assertEquals(Phase.Error, expired.getStatus().verdict());
		assertTrue(this.execution.actions.isEmpty());
		TrialRun finished = run();
		finished.setStatus(new TrialRun.Status(Phase.Passed, "legacy", CLOCK.instant().toString(),
				CLOCK.instant().toString(), null, this.execution.checks, null, Map.of(),
				new TrialRun.DataAge(CLOCK.instant().toString(), 0)));
		List<RunEvidence> published = new ArrayList<>();
		var reconciler = new TrialRunReconciler(ignored -> this.execution, CLOCK, published::add);
		assertTrue(reconciler.reconcile(finished, null).isPatchStatus());
		assertEquals(Phase.Passed, published.getFirst().verdict());
		assertEquals(0, published.getFirst().dataAge().seconds());
		assertTrue(reconciler.cleanup(run(), null).isRemoveFinalizer());
	}

	private TrialRun run() {
		var trial = new TrialSpec(null, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300);
		TrialRun run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		run.getMetadata().setName("fixture-run");
		run.getMetadata().setNamespace("default");
		run.setSpec(new TrialRun.Spec("fixture", "uid", 1, trial));
		return run;
	}

	private void reconcile(TrialRun run, Phase expected) {
		assertTrue(this.reconciler.reconcile(run, null).isPatchStatus());
		assertEquals(expected, run.getStatus().phase());
	}

	private static class Execution implements TrialExecution {

		private final List<String> actions = new ArrayList<>();

		private final List<CheckResult> checks = List.of(new CheckResult("fixture", Phase.Passed, "matched", 1));

		private IOException failure;

		private boolean cleanupReady = true;

		private boolean cleanupFailure;

		private Instant newest = CLOCK.instant().minusSeconds(60);

		@Override
		public void prepare(TrialRun run, Duration timeout) {
			this.actions.add("prepare");
		}

		@Override
		public void fetch(TrialRun run, Duration timeout) throws IOException {
			this.actions.add("fetch");
			if (this.failure != null) {
				throw this.failure;
			}
		}

		@Override
		public void restore(TrialRun run, Duration timeout) {
			this.actions.add("restore");
		}

		@Override
		public List<CheckResult> check(TrialRun run, Duration timeout) {
			this.actions.add("check");
			return this.checks;
		}

		@Override
		public Instant dataTimestamp(TrialRun run, Duration timeout) {
			return this.newest;
		}

		@Override
		public boolean cleanup(TrialRun run) throws IOException {
			this.actions.add("cleanup");
			if (this.cleanupFailure) {
				throw new IOException("Cluster unavailable");
			}
			return this.cleanupReady;
		}

	}

}

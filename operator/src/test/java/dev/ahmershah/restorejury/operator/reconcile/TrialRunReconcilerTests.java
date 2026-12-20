package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.backup.BackupIntegrityException;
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

	private TrialRun run() {
		var trial = new TrialSpec(null, TrialSpec.Engine.PostgreSQL, "18", null, List.of(), 300);
		TrialRun run = new TrialRun();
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
		public boolean cleanup(TrialRun run) {
			this.actions.add("cleanup");
			return this.cleanupReady;
		}

	}

}

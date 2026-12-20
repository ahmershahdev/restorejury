package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeoutException;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.Verdict;
import dev.ahmershah.restorejury.operator.backup.BackupIntegrityException;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialRun.Status;
import dev.ahmershah.restorejury.operator.workspace.PostgresRestore.RestoreFailedException;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;

@ControllerConfiguration
public class TrialRunReconciler implements Reconciler<TrialRun> {

	private final TrialExecution execution;

	private final Clock clock;

	public TrialRunReconciler(TrialExecution execution, Clock clock) {
		this.execution = execution;
		this.clock = clock;
	}

	@Override
	public UpdateControl<TrialRun> reconcile(TrialRun run, Context<TrialRun> context) {
		Status current = run.getStatus();
		if (current == null || current.phase() == null) {
			return transition(run, Phase.Pending, "Trial queued", null, null, List.of());
		}
		Phase phase = current.phase();
		if (phase.isTerminal() || phase == Phase.Cleaning) {
			return UpdateControl.noUpdate();
		}
		Instant started = current.startedAt() == null ? this.clock.instant() : Instant.parse(current.startedAt());
		try {
			return switch (phase) {
				case Pending -> transition(run, Phase.Fetching, "Fetching backup", started, null, List.of());
				case Fetching -> {
					this.execution.prepare(run, remaining(run, started));
					this.execution.fetch(run, remaining(run, started));
					yield transition(run, Phase.Restoring, "Restoring backup", started, null, List.of());
				}
				case Restoring -> {
					this.execution.restore(run, remaining(run, started));
					yield transition(run, Phase.Checking, "Checking restored data", started, null, List.of());
				}
				case Checking -> {
					List<CheckResult> checks = this.execution.check(run, remaining(run, started));
					remaining(run, started);
					Verdict verdict = Verdict.fromChecks(checks);
					yield transition(run, Phase.Cleaning, verdict.reason(), started, verdict.phase(), checks);
				}
				default -> UpdateControl.noUpdate();
			};
		}
		catch (BackupIntegrityException | RestoreFailedException ex) {
			return transition(run, Phase.Cleaning, ex.getMessage(), started, Phase.Failed, List.of());
		}
		catch (TimeoutException ex) {
			return transition(run, Phase.Cleaning, "Trial exceeded its time limit", started, Phase.Error, List.of());
		}
		catch (IOException | RuntimeException ex) {
			return transition(run, Phase.Cleaning, "Trial could not complete during " + phase, started, Phase.Error,
					List.of());
		}
	}

	private Duration remaining(TrialRun run, Instant started) throws TimeoutException {
		Duration remaining = Duration.between(this.clock.instant(),
				started.plusSeconds(run.getSpec().trial().timeLimitSeconds()));
		if (remaining.isNegative() || remaining.isZero()) {
			throw new TimeoutException();
		}
		return remaining;
	}

	private UpdateControl<TrialRun> transition(TrialRun run, Phase phase, String reason, Instant started, Phase verdict,
			List<CheckResult> checks) {
		run.setStatus(new Status(phase, reason, started == null ? null : started.toString(), null, verdict, checks));
		return UpdateControl.patchStatus(run).reschedule();
	}

}

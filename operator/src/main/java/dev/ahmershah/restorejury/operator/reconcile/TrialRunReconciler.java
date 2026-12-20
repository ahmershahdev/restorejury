package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.Verdict;
import dev.ahmershah.restorejury.operator.backup.BackupIntegrityException;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialRun.DataAge;
import dev.ahmershah.restorejury.operator.resources.TrialRun.Status;
import io.javaoperatorsdk.operator.api.reconciler.Cleaner;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.DeleteControl;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@ControllerConfiguration(finalizerName = "restorejury.ahmershah.dev/cleanup")
public class TrialRunReconciler implements Reconciler<TrialRun>, Cleaner<TrialRun> {

	private static final Logger LOGGER = LoggerFactory.getLogger(TrialRunReconciler.class);

	private final Function<TrialRun, TrialExecution> execution;

	private final Clock clock;

	public TrialRunReconciler(TrialExecution execution, Clock clock) {
		this(run -> execution, clock);
	}

	public TrialRunReconciler(Function<TrialRun, TrialExecution> execution, Clock clock) {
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
		if (phase.isTerminal()) {
			return UpdateControl.noUpdate();
		}
		if (phase == Phase.Cleaning) {
			return finish(run, current);
		}
		Instant started = current.startedAt() == null ? this.clock.instant() : Instant.parse(current.startedAt());
		try {
			TrialExecution selected = this.execution.apply(run);
			return switch (phase) {
				case Pending -> transition(run, Phase.Fetching, "Fetching backup", started, null, List.of());
				case Fetching -> {
					selected.prepare(run, remaining(run, started));
					selected.fetch(run, remaining(run, started));
					yield transition(run, Phase.Restoring, "Restoring backup", started, null, List.of());
				}
				case Restoring -> {
					selected.restore(run, remaining(run, started));
					yield transition(run, Phase.Checking, "Checking restored data", started, null, List.of());
				}
				case Checking -> check(run, selected, started);
				default -> UpdateControl.noUpdate();
			};
		}
		catch (BackupIntegrityException | RestoreRejectedException ex) {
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

	private UpdateControl<TrialRun> check(TrialRun run, TrialExecution selected, Instant started)
			throws IOException, TimeoutException {
		List<CheckResult> checks = selected.check(run, remaining(run, started));
		DataAge age;
		try {
			age = measureDataAge(selected, run, started);
		}
		catch (IOException ex) {
			return transition(run, Phase.Cleaning, "Data age query could not complete", started, Phase.Error, checks);
		}
		remaining(run, started);
		Verdict verdict = Verdict.fromChecks(checks);
		return transition(run, Phase.Cleaning, verdict.reason(), started, verdict.phase(), checks, age);
	}

	@Override
	public DeleteControl cleanup(TrialRun run, Context<TrialRun> context) {
		return cleanupComplete(run) ? DeleteControl.defaultDelete()
				: DeleteControl.noFinalizerRemoval().rescheduleAfter(2000);
	}

	private UpdateControl<TrialRun> finish(TrialRun run, Status current) {
		if (!cleanupComplete(run)) {
			return UpdateControl.<TrialRun>noUpdate().rescheduleAfter(Duration.ofSeconds(2));
		}
		Phase verdict = current.verdict() == null ? Phase.Error : current.verdict();
		Instant started = current.startedAt() == null ? null : Instant.parse(current.startedAt());
		run.setStatus(
				nextStatus(run, verdict, current.reason(), started, verdict, current.checks(), current.dataAge()));
		return UpdateControl.patchStatus(run);
	}

	private boolean cleanupComplete(TrialRun run) {
		try {
			return this.execution.apply(run).cleanup(run);
		}
		catch (IOException | RuntimeException ex) {
			LOGGER.warn("Cleanup for run {} will retry ({})", run.getMetadata().getUid(),
					ex.getClass().getSimpleName());
			return false;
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
		return transition(run, phase, reason, started, verdict, checks, null);
	}

	private UpdateControl<TrialRun> transition(TrialRun run, Phase phase, String reason, Instant started, Phase verdict,
			List<CheckResult> checks, DataAge age) {
		run.setStatus(nextStatus(run, phase, reason, started, verdict, checks, age));
		return UpdateControl.patchStatus(run).reschedule();
	}

	private Status nextStatus(TrialRun run, Phase phase, String reason, Instant started, Phase verdict,
			List<CheckResult> checks, DataAge age) {
		Instant now = this.clock.instant();
		Status previous = run.getStatus();
		var durations = new LinkedHashMap<String, Long>();
		if (previous != null) {
			durations.putAll(previous.phaseDurationsMillis());
			if (previous.phase() != null && previous.phaseStartedAt() != null && !previous.phase().isTerminal()) {
				long elapsed = Duration.between(Instant.parse(previous.phaseStartedAt()), now).toMillis();
				durations.put(previous.phase().name(), Math.max(0, elapsed));
			}
		}
		return new Status(phase, reason, started == null ? null : started.toString(),
				phase.isTerminal() ? now.toString() : null, verdict, checks, phase.isTerminal() ? null : now.toString(),
				durations, age);
	}

	private DataAge measureDataAge(TrialExecution selected, TrialRun run, Instant started)
			throws IOException, TimeoutException {
		if (run.getSpec().trial().dataAgeQuery() == null) {
			return null;
		}
		Instant newest = selected.dataTimestamp(run, remaining(run, started));
		Instant now = this.clock.instant();
		if (newest.isAfter(now)) {
			throw new IOException("Data age timestamp is in the future");
		}
		return new DataAge(newest.toString(), Duration.between(newest, now).toSeconds());
	}

}

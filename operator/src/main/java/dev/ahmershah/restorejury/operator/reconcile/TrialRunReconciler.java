package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import dev.ahmershah.restorejury.core.Verdict;
import dev.ahmershah.restorejury.operator.backup.BackupIntegrityException;
import dev.ahmershah.restorejury.operator.evidence.EvidencePublisher;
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

	private final EvidencePublisher publisher;

	public TrialRunReconciler(TrialExecution execution, Clock clock) {
		this(run -> execution, clock);
	}

	public TrialRunReconciler(Function<TrialRun, TrialExecution> execution, Clock clock) {
		this(execution, clock, null);
	}

	public TrialRunReconciler(Function<TrialRun, TrialExecution> execution, Clock clock, EvidencePublisher publisher) {
		this.execution = execution;
		this.clock = clock;
		this.publisher = publisher;
	}

	@Override
	public UpdateControl<TrialRun> reconcile(TrialRun run, Context<TrialRun> context) {
		Status current = run.getStatus();
		if (current == null || current.phase() == null) {
			return transition(run, Phase.Pending, "Trial queued", null, null, List.of());
		}
		return switch (current.phase()) {
			case Passed, Failed, Error ->
				needsPublication(current) ? publishFinalized(run, current) : UpdateControl.noUpdate();
			case Cleaning -> finish(run, current);
			case Pending, Fetching, Restoring, Checking -> advance(run, current);
		};
	}

	private UpdateControl<TrialRun> advance(TrialRun run, Status current) {
		Phase phase = current.phase();
		Instant started = current.startedAt() == null ? this.clock.instant() : Instant.parse(current.startedAt());
		try {
			TrialExecution selected = this.execution.apply(run);
			if (phase == Phase.Pending) {
				return transition(run, Phase.Fetching, "Fetching backup", started, null, List.of());
			}
			if (phase == Phase.Fetching) {
				selected.prepare(run, remaining(run, started));
				selected.fetch(run, remaining(run, started));
				return transition(run, Phase.Restoring, "Restoring backup", started, null, List.of());
			}
			if (phase == Phase.Restoring) {
				selected.restore(run, remaining(run, started));
				return transition(run, Phase.Checking, "Checking restored data", started, null, List.of());
			}
			return check(run, selected, started);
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
		Status current = run.getStatus();
		if (!cleanupComplete(run) || (needsPublication(current) && !publish(run, current))) {
			return DeleteControl.noFinalizerRemoval().rescheduleAfter(2000);
		}
		return DeleteControl.defaultDelete();
	}

	private UpdateControl<TrialRun> finish(TrialRun run, Status current) {
		if (needsPublication(current)) {
			return publishFinalized(run, current);
		}
		if (!cleanupComplete(run)) {
			return UpdateControl.<TrialRun>noUpdate().rescheduleAfter(Duration.ofSeconds(2));
		}
		Phase verdict = current.verdict() == null ? Phase.Error : current.verdict();
		Instant started = current.startedAt() == null ? null : Instant.parse(current.startedAt());
		Status completed = nextStatus(run, verdict, current.reason(), started, verdict, current.checks(),
				current.dataAge());
		if (this.publisher != null) {
			// Persist the immutable payload before sending it, so a retry after an
			// ambiguous response is identical.
			run.setStatus(completed.withPhase(Phase.Cleaning, false));
			return UpdateControl.patchStatus(run).reschedule();
		}
		run.setStatus(completed);
		return UpdateControl.patchStatus(run);
	}

	private boolean needsPublication(Status status) {
		return this.publisher != null && status != null && status.finishedAt() != null && !status.evidencePublished();
	}

	private UpdateControl<TrialRun> publishFinalized(TrialRun run, Status status) {
		if (!publish(run, status)) {
			return UpdateControl.<TrialRun>noUpdate().rescheduleAfter(Duration.ofSeconds(2));
		}
		run.setStatus(status.withPhase(status.verdict() == null ? status.phase() : status.verdict(), true));
		return UpdateControl.patchStatus(run);
	}

	private boolean publish(TrialRun run, Status status) {
		try {
			var spec = run.getSpec();
			var trial = spec.trial();
			var metadata = run.getMetadata();
			var identity = new RunEvidence.Trial(spec.trialUid(), metadata.getNamespace(), spec.trialName(),
					spec.trialGeneration(), trial.engine().name(), trial.engineVersion(), trial.schedule(),
					trial.timeZone(), trial.timeLimitSeconds());
			var age = status.dataAge() == null ? null
					: new RunEvidence.DataAge(status.dataAge().newestDataAt(), status.dataAge().seconds());
			this.publisher.publish(new RunEvidence(UUID.fromString(metadata.getUid()), identity, metadata.getName(),
					status.verdict() == null ? status.phase() : status.verdict(), status.reason(), status.startedAt(),
					status.finishedAt(), status.checks(), status.phaseDurationsMillis(), age, status.events()));
			return true;
		}
		catch (IOException | RuntimeException ex) {
			LOGGER.warn("Evidence publication for run {} will retry ({})", run.getMetadata().getUid(),
					ex.getClass().getSimpleName());
			return false;
		}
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
		var events = new ArrayList<RunEvidence.Event>();
		if (previous != null) {
			durations.putAll(previous.phaseDurationsMillis());
			events.addAll(previous.events());
			if (previous.phase() != null && previous.phaseStartedAt() != null) {
				long elapsed = Duration.between(Instant.parse(previous.phaseStartedAt()), now).toMillis();
				durations.put(previous.phase().name(), Math.max(0, elapsed));
			}
		}
		events.add(new RunEvidence.Event(now.toString(), phase, reason));
		return new Status(phase, reason, started == null ? null : started.toString(),
				phase.isTerminal() ? now.toString() : null, verdict, checks, phase.isTerminal() ? null : now.toString(),
				durations, age, false, events);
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

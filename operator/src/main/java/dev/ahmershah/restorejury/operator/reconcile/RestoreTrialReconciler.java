package dev.ahmershah.restorejury.operator.reconcile;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.RestoreTrial;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.ConcurrencyPolicy;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;
import org.springframework.scheduling.support.CronExpression;

@ControllerConfiguration
public class RestoreTrialReconciler implements Reconciler<RestoreTrial> {

	private final KubernetesClient client;

	private final Clock clock;

	public RestoreTrialReconciler(KubernetesClient client) {
		this(client, Clock.systemUTC());
	}

	RestoreTrialReconciler(KubernetesClient client, Clock clock) {
		this.client = client;
		this.clock = clock;
	}

	@Override
	public UpdateControl<RestoreTrial> reconcile(RestoreTrial trial, Context<RestoreTrial> context) {
		long generation = trial.getMetadata().getGeneration();
		var previous = trial.getStatus();
		if (trial.getSpec().schedule() != null) {
			return reconcileSchedule(trial, generation, previous);
		}
		if (previous != null && Objects.equals(previous.observedGeneration(), generation)
				&& previous.lastPhase() != null && previous.lastPhase().isTerminal()) {
			return UpdateControl.noUpdate();
		}
		String runName = runName(trial, generation);
		TrialRun run = runIfAllowed(trial, runName, generation);
		if (run == null) {
			return UpdateControl.<RestoreTrial>noUpdate().rescheduleAfter(Duration.ofSeconds(2));
		}
		Phase phase = phase(run);
		var status = new RestoreTrial.Status(runName, phase, generation);
		UpdateControl<RestoreTrial> update = updateStatus(trial, status);
		return phase.isTerminal() ? update : update.rescheduleAfter(Duration.ofSeconds(2));
	}

	private UpdateControl<RestoreTrial> reconcileSchedule(RestoreTrial trial, long generation,
			RestoreTrial.Status previous) {
		Instant now = this.clock.instant();
		String lastRunName = previous == null ? null : previous.lastRunName();
		Phase lastPhase = latestPhase(trial, previous);
		Instant next;
		CronExpression cron;
		ZoneId zone;
		try {
			cron = CronExpression.parse("0 " + trial.getSpec().schedule().strip());
			zone = ZoneId.of(trial.getSpec().timeZone());
			next = scheduledInstant(previous, generation, cron, zone, now);
			if (next == null) {
				throw new IllegalArgumentException("Cron expression has no future occurrence");
			}
		}
		catch (IllegalArgumentException | DateTimeException ex) {
			return updateStatus(trial, new RestoreTrial.Status(lastRunName, lastPhase, generation, null,
					"Invalid cron expression or time zone"));
		}
		if (!next.isAfter(now)) {
			String name = runName(trial, generation) + "-" + next.getEpochSecond();
			TrialRun run = runIfAllowed(trial, name, generation);
			if (run != null) {
				lastRunName = name;
				lastPhase = phase(run);
			}
			next = next(cron, zone, now);
			if (next == null) {
				return updateStatus(trial, new RestoreTrial.Status(lastRunName, lastPhase, generation, null,
						"Cron expression has no future occurrence"));
			}
		}
		var update = updateStatus(trial,
				new RestoreTrial.Status(lastRunName, lastPhase, generation, next.toString(), null));
		Duration delay = Duration.between(now, next);
		return update
			.rescheduleAfter(lastPhase != null && !lastPhase.isTerminal() && delay.compareTo(Duration.ofSeconds(2)) > 0
					? Duration.ofSeconds(2) : delay);
	}

	private Phase latestPhase(RestoreTrial trial, RestoreTrial.Status previous) {
		if (previous == null || previous.lastRunName() == null) {
			return null;
		}
		TrialRun last = findRun(trial, previous.lastRunName());
		if (last != null && ownedBy(trial, last)) {
			return phase(last);
		}
		return previous.lastPhase() != null && previous.lastPhase().isTerminal() ? previous.lastPhase() : null;
	}

	private static Instant scheduledInstant(RestoreTrial.Status previous, long generation, CronExpression cron,
			ZoneId zone, Instant now) {
		return previous != null && Objects.equals(previous.observedGeneration(), generation)
				&& previous.nextScheduledAt() != null ? Instant.parse(previous.nextScheduledAt())
						: next(cron, zone, now);
	}

	private TrialRun runIfAllowed(RestoreTrial trial, String name, long generation) {
		TrialRun run = findRun(trial, name);
		if (run == null && overlaps(trial)) {
			return null;
		}
		run = run == null ? findOrCreateRun(trial, name, generation) : run;
		validateRun(trial, generation, run);
		return run;
	}

	private static Instant next(CronExpression cron, ZoneId zone, Instant now) {
		var value = cron.next(now.atZone(zone));
		return value == null ? null : value.toInstant();
	}

	private boolean overlaps(RestoreTrial trial) {
		if (trial.getSpec().concurrencyPolicy() == ConcurrencyPolicy.Allow) {
			return false;
		}
		return this.client.resources(TrialRun.class)
			.inNamespace(trial.getMetadata().getNamespace())
			.list()
			.getItems()
			.stream()
			.anyMatch(run -> ownedBy(trial, run) && !phase(run).isTerminal());
	}

	private static String runName(RestoreTrial trial, long generation) {
		return "trial-" + UUID.fromString(trial.getMetadata().getUid()) + "-" + generation;
	}

	private static Phase phase(TrialRun run) {
		return run.getStatus() == null || run.getStatus().phase() == null ? Phase.Pending : run.getStatus().phase();
	}

	private static void validateRun(RestoreTrial trial, long generation, TrialRun run) {
		if (!ownedBy(trial, run) || generation != run.getSpec().trialGeneration()
				|| !trial.getMetadata().getName().equals(run.getSpec().trialName())
				|| !trial.getSpec().equals(run.getSpec().trial())) {
			throw new IllegalStateException("Existing run does not belong to this trial generation");
		}
	}

	private static boolean ownedBy(RestoreTrial trial, TrialRun run) {
		String uid = trial.getMetadata().getUid();
		return uid.equals(run.getSpec().trialUid()) && run.getMetadata()
			.getOwnerReferences()
			.stream()
			.anyMatch(owner -> uid.equals(owner.getUid()) && Boolean.TRUE.equals(owner.getController()));
	}

	private static UpdateControl<RestoreTrial> updateStatus(RestoreTrial trial, RestoreTrial.Status status) {
		if (!status.equals(trial.getStatus())) {
			trial.setStatus(status);
			return UpdateControl.patchStatus(trial);
		}
		return UpdateControl.noUpdate();
	}

	private TrialRun findRun(RestoreTrial trial, String name) {
		return this.client.resources(TrialRun.class)
			.inNamespace(trial.getMetadata().getNamespace())
			.withName(name)
			.get();
	}

	private TrialRun findOrCreateRun(RestoreTrial trial, String runName, long generation) {
		var resource = this.client.resources(TrialRun.class)
			.inNamespace(trial.getMetadata().getNamespace())
			.withName(runName);
		TrialRun run = resource.get();
		if (run != null) {
			return run;
		}
		TrialRun desired = new TrialRun();
		desired.getMetadata().setNamespace(trial.getMetadata().getNamespace());
		desired.getMetadata().setName(runName);
		desired.getMetadata()
			.setOwnerReferences(List.of(new OwnerReferenceBuilder().withApiVersion(trial.getApiVersion())
				.withKind(trial.getKind())
				.withName(trial.getMetadata().getName())
				.withUid(trial.getMetadata().getUid())
				.withController(true)
				.build()));
		desired.setSpec(new TrialRun.Spec(trial.getMetadata().getName(), trial.getMetadata().getUid(), generation,
				trial.getSpec()));
		try {
			return this.client.resource(desired).create();
		}
		catch (KubernetesClientException ex) {
			if (ex.getCode() != 409) {
				throw ex;
			}
			return resource.require();
		}
	}

}

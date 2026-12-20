package dev.ahmershah.restorejury.operator.reconcile;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.RestoreTrial;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.api.reconciler.ControllerConfiguration;
import io.javaoperatorsdk.operator.api.reconciler.Reconciler;
import io.javaoperatorsdk.operator.api.reconciler.UpdateControl;

@ControllerConfiguration
public class RestoreTrialReconciler implements Reconciler<RestoreTrial> {

	private final KubernetesClient client;

	public RestoreTrialReconciler(KubernetesClient client) {
		this.client = client;
	}

	@Override
	public UpdateControl<RestoreTrial> reconcile(RestoreTrial trial, Context<RestoreTrial> context) {
		long generation = trial.getMetadata().getGeneration();
		var previous = trial.getStatus();
		if (previous != null && Objects.equals(previous.observedGeneration(), generation)
				&& previous.lastPhase() != null && previous.lastPhase().isTerminal()) {
			return UpdateControl.noUpdate();
		}
		String uid = trial.getMetadata().getUid();
		String runName = "trial-" + UUID.fromString(uid) + "-" + generation;
		TrialRun run = findOrCreateRun(trial, runName, generation);
		if (!uid.equals(run.getSpec().trialUid()) || generation != run.getSpec().trialGeneration()
				|| !trial.getMetadata().getName().equals(run.getSpec().trialName())
				|| !trial.getSpec().equals(run.getSpec().trial())
				|| run.getMetadata()
					.getOwnerReferences()
					.stream()
					.noneMatch(owner -> uid.equals(owner.getUid()) && Boolean.TRUE.equals(owner.getController()))) {
			throw new IllegalStateException("Existing run does not belong to this trial generation");
		}
		Phase phase = run.getStatus() == null || run.getStatus().phase() == null ? Phase.Pending
				: run.getStatus().phase();
		var status = new RestoreTrial.Status(runName, phase, generation);
		UpdateControl<RestoreTrial> update = UpdateControl.noUpdate();
		if (!status.equals(previous)) {
			trial.setStatus(status);
			update = UpdateControl.patchStatus(trial);
		}
		return phase.isTerminal() ? update : update.rescheduleAfter(Duration.ofSeconds(2));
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

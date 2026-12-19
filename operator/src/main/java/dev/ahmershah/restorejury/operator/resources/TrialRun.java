package dev.ahmershah.restorejury.operator.resources;

import dev.ahmershah.restorejury.core.Phase;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Version;

@Group("restorejury.ahmershah.dev")
@Version("v1alpha1")
public class TrialRun extends CustomResource<TrialRun.Spec, TrialRun.Status> implements Namespaced {

	public record Spec(String trialName, String trialUid, long trialGeneration, TrialSpec trial) {
	}

	public record Status(Phase phase, String reason, String startedAt, String finishedAt) {
	}

}

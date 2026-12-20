package dev.ahmershah.restorejury.operator.resources;

import java.util.List;

import dev.ahmershah.restorejury.core.CheckResult;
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

	public record Status(Phase phase, String reason, String startedAt, String finishedAt, Phase verdict,
			List<CheckResult> checks) {

		public Status {
			checks = checks == null ? List.of() : List.copyOf(checks);
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt) {
			this(phase, reason, startedAt, finishedAt, phase != null && phase.isTerminal() ? phase : null, List.of());
		}

	}

}

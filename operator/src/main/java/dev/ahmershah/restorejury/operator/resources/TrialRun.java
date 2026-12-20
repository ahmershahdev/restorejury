package dev.ahmershah.restorejury.operator.resources;

import java.util.List;
import java.util.Map;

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
			List<CheckResult> checks, String phaseStartedAt, Map<String, Long> phaseDurationsMillis, DataAge dataAge) {

		public Status {
			checks = checks == null ? List.of() : List.copyOf(checks);
			phaseDurationsMillis = phaseDurationsMillis == null ? Map.of() : Map.copyOf(phaseDurationsMillis);
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt, Phase verdict,
				List<CheckResult> checks) {
			this(phase, reason, startedAt, finishedAt, verdict, checks, null, null, null);
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt) {
			this(phase, reason, startedAt, finishedAt, phase != null && phase.isTerminal() ? phase : null, List.of());
		}

	}

	public record DataAge(String newestDataAt, long seconds) {
	}

}

package dev.ahmershah.restorejury.operator.resources;

import java.util.List;
import java.util.Map;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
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
			List<CheckResult> checks, String phaseStartedAt, Map<String, Long> phaseDurationsMillis, DataAge dataAge,
			boolean evidencePublished, List<RunEvidence.Event> events) {

		public Status {
			checks = checks == null ? List.of() : List.copyOf(checks);
			phaseDurationsMillis = phaseDurationsMillis == null ? Map.of() : Map.copyOf(phaseDurationsMillis);
			events = events == null ? List.of() : List.copyOf(events);
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt, Phase verdict,
				List<CheckResult> checks, String phaseStartedAt, Map<String, Long> phaseDurationsMillis,
				DataAge dataAge, boolean evidencePublished) {
			this(phase, reason, startedAt, finishedAt, verdict, checks, phaseStartedAt, phaseDurationsMillis, dataAge,
					evidencePublished, List.of());
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt, Phase verdict,
				List<CheckResult> checks, String phaseStartedAt, Map<String, Long> phaseDurationsMillis,
				DataAge dataAge) {
			this(phase, reason, startedAt, finishedAt, verdict, checks, phaseStartedAt, phaseDurationsMillis, dataAge,
					false, List.of());
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt, Phase verdict,
				List<CheckResult> checks) {
			this(phase, reason, startedAt, finishedAt, verdict, checks, null, null, null);
		}

		public Status(Phase phase, String reason, String startedAt, String finishedAt) {
			this(phase, reason, startedAt, finishedAt, phase != null && phase.isTerminal() ? phase : null, List.of());
		}

		public Status withPhase(Phase phase, boolean published) {
			return new Status(phase, this.reason, this.startedAt, this.finishedAt, this.verdict, this.checks,
					this.phaseStartedAt, this.phaseDurationsMillis, this.dataAge, published, this.events);
		}

	}

	public record DataAge(String newestDataAt, long seconds) {
	}

}

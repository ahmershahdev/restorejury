package dev.ahmershah.restorejury.operator.resources;

import dev.ahmershah.restorejury.core.Phase;
import io.fabric8.kubernetes.api.model.Namespaced;
import io.fabric8.kubernetes.client.CustomResource;
import io.fabric8.kubernetes.model.annotation.Group;
import io.fabric8.kubernetes.model.annotation.Version;

@Group("restorejury.ahmershah.dev")
@Version("v1alpha1")
public class RestoreTrial extends CustomResource<TrialSpec, RestoreTrial.Status> implements Namespaced {

	public record Status(String lastRunName, Phase lastPhase, Long observedGeneration, String nextScheduledAt,
			String scheduleError) {

		public Status(String lastRunName, Phase lastPhase, Long observedGeneration) {
			this(lastRunName, lastPhase, observedGeneration, null, null);
		}

	}

}

package dev.ahmershah.restorejury.operator.evidence;

import java.io.IOException;

import dev.ahmershah.restorejury.core.RunEvidence;

@FunctionalInterface
public interface EvidencePublisher {

	void publish(RunEvidence evidence) throws IOException;

}

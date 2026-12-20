package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.operator.resources.TrialRun;

public interface TrialExecution {

	void prepare(TrialRun run, Duration timeout) throws IOException;

	void fetch(TrialRun run, Duration timeout) throws IOException;

	void restore(TrialRun run, Duration timeout) throws IOException;

	List<CheckResult> check(TrialRun run, Duration timeout) throws IOException;

	Instant dataTimestamp(TrialRun run, Duration timeout) throws IOException;

	boolean cleanup(TrialRun run) throws IOException;

}

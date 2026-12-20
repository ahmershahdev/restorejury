package dev.ahmershah.restorejury.api.metrics;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import dev.ahmershah.restorejury.api.evidence.EvidenceRepository;
import dev.ahmershah.restorejury.core.RunEvidence;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class EvidenceMetrics {

	private static final Logger LOGGER = LoggerFactory.getLogger(EvidenceMetrics.class);

	private final EvidenceRepository repository;

	private final MultiGauge verdicts;

	private final MultiGauge overdue;

	private final MultiGauge dataAge;

	private final MultiGauge recoveryTime;

	private final AtomicInteger refreshSuccess = new AtomicInteger();

	public EvidenceMetrics(EvidenceRepository repository, MeterRegistry registry) {
		this.repository = repository;
		this.verdicts = MultiGauge.builder("restorejury.trial.last.verdict")
			.description("Most recent recorded verdict")
			.register(registry);
		this.overdue = MultiGauge.builder("restorejury.trial.overdue")
			.description("Recorded scheduled trial is overdue")
			.register(registry);
		this.dataAge = MultiGauge.builder("restorejury.trial.data.age")
			.baseUnit("seconds")
			.description("Age of restored data at check time")
			.register(registry);
		this.recoveryTime = MultiGauge.builder("restorejury.trial.recovery.duration")
			.baseUnit("seconds")
			.description("Time spent fetching, restoring, and checking")
			.register(registry);
		Gauge.builder("restorejury.metrics.refresh.success", this.refreshSuccess, AtomicInteger::get)
			.description("Whether the last evidence metrics refresh succeeded")
			.register(registry);
	}

	@Scheduled(fixedDelayString = "${restorejury.metrics.refresh:30s}")
	public synchronized void refresh() {
		try {
			List<MultiGauge.Row<?>> verdictRows = new ArrayList<>();
			List<MultiGauge.Row<?>> overdueRows = new ArrayList<>();
			List<MultiGauge.Row<?>> ageRows = new ArrayList<>();
			List<MultiGauge.Row<?>> recoveryRows = new ArrayList<>();
			Instant now = Instant.now();
			for (RunEvidence evidence : this.repository.latestTrials()) {
				var trial = evidence.trial();
				Tags tags = Tags.of("namespace", trial.namespace(), "trial", trial.name(), "trial_uid", trial.uid());
				verdictRows.add(MultiGauge.Row.of(tags.and("verdict", evidence.verdict().name()), 1));
				if (trial.schedule() != null) {
					overdueRows.add(MultiGauge.Row.of(tags, overdue(evidence, now) ? 1 : 0));
				}
				if (evidence.dataAge() != null) {
					ageRows.add(MultiGauge.Row.of(tags, evidence.dataAge().seconds()));
				}
				Long recovery = RunEvidence.recoveryTimeMillis(evidence);
				if (recovery != null) {
					recoveryRows.add(MultiGauge.Row.of(tags, recovery / 1000.0));
				}
			}
			this.verdicts.register(verdictRows, true);
			this.overdue.register(overdueRows, true);
			this.dataAge.register(ageRows, true);
			this.recoveryTime.register(recoveryRows, true);
			this.refreshSuccess.set(1);
		}
		catch (RuntimeException ex) {
			this.refreshSuccess.set(0);
			LOGGER.warn("Evidence metrics refresh failed ({})", ex.getClass().getSimpleName());
		}
	}

	static boolean overdue(RunEvidence evidence, Instant now) {
		var trial = evidence.trial();
		if (trial.schedule() == null) {
			return false;
		}
		try {
			var next = CronExpression.parse("0 " + trial.schedule().strip())
				.next(Instant.parse(evidence.finishedAt()).atZone(ZoneId.of(trial.timeZone())));
			return next != null && !now.isBefore(next.toInstant().plusSeconds(trial.timeLimitSeconds()));
		}
		catch (IllegalArgumentException | DateTimeException ex) {
			return false;
		}
	}

}

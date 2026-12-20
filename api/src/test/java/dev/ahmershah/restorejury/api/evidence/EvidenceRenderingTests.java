package dev.ahmershah.restorejury.api.evidence;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import dev.ahmershah.restorejury.core.CheckResult;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvidenceRenderingTests {

	private static final String FINISHED = "2026-12-20T00:00:00Z";

	private static final RunEvidence.Trial TRIAL = new RunEvidence.Trial("uid", "fixture", "<accounts>", 1,
			"PostgreSQL", "18", null, "UTC", 300);

	@Test
	void cursorRoundTripsAndRejectsInvalidBoundaries() {
		var json = JsonMapper.builder().build();
		var cursor = new EvidenceCursor.Run(FINISHED, UUID.randomUUID());
		assertEquals(cursor,
				EvidenceCursor.decode(json, EvidenceCursor.encode(json, cursor), EvidenceCursor.Run.class));
		assertNull(EvidenceCursor.decode(json, null, EvidenceCursor.Run.class));
		for (String invalid : List.of("!", "x".repeat(1025), EvidenceCursor.encode(json, null),
				EvidenceCursor.encode(json, Map.of("finishedAt", "0000-01-01T00:00:00Z", "id", cursor.id())),
				EvidenceCursor.encode(json, Map.of("finishedAt", "+10000-01-01T00:00:00Z", "id", cursor.id())))) {
			assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
					() -> EvidenceCursor.decode(json, invalid, EvidenceCursor.Run.class))
				.getStatusCode());
		}
	}

	@Test
	void printableReportEscapesDataAndDisplaysMeasurementsAndChecks() {
		var evidence = new RunEvidence(UUID.randomUUID(), TRIAL, "<run>", Phase.Passed, "<reason>", FINISHED, FINISHED,
				List.of(new CheckResult("<check>", Phase.Passed, "<match>", 20)), Map.of("Restoring", 10L),
				new RunEvidence.DataAge(FINISHED, 1),
				List.of(new RunEvidence.Event(FINISHED, Phase.Passed, "<event>")));
		var entry = new EvidenceRepository.ReportEntry(evidence, 1L, null, "hash");
		var report = new EvidenceReport.Report(TRIAL, "2026-12-20", "2026-12-20", FINISHED, 1, 0, 0,
				new EvidenceVerifier.Verification(1, false, null), List.of(entry));
		String html = PrintableEvidenceReport.render(report, "nonce");
		assertTrue(html.contains("nonce=\"nonce\""));
		assertTrue(html.contains("Chain verification: Invalid"));
		for (String value : List.of("accounts", "run", "reason", "check", "match", "event")) {
			assertTrue(html.contains("&lt;" + value + "&gt;"));
			assertFalse(html.contains("<" + value + ">"));
		}
		assertTrue(html.contains("Data age (seconds)</dt><dd>1"));
		assertTrue(html.contains("Restoring (ms)</dt><dd>10"));
		assertTrue(html.contains("Activity log"));
		assertTrue(html.contains("Unavailable"));
	}

	@Test
	void emptyDateRangeIsExplicitAndInvalidFiltersAreRejected() {
		var report = new EvidenceReport.Report(TRIAL, "2026-12-20", "2026-12-20", FINISHED, 0, 0, 0,
				new EvidenceVerifier.Verification(0, true, null), List.of());
		assertTrue(PrintableEvidenceReport.render(report, "nonce").contains("No completed runs in this date range"));
		var repository = mock(EvidenceRepository.class);
		var query = new EvidenceQueryController(repository);
		var service = new EvidenceReport(repository, mock(EvidenceVerifier.class));
		var today = LocalDate.parse("2026-12-20");
		assertThrows(ResponseStatusException.class, () -> service.create("x".repeat(129), today, today));
		assertThrows(ResponseStatusException.class, () -> service.create("uid", LocalDate.of(0, 1, 1), today));
		assertThrows(ResponseStatusException.class, () -> service.create("uid", today, LocalDate.of(10000, 1, 1)));
		assertThrows(ResponseStatusException.class, () -> service.create("uid", today, today.minusDays(1)));
		assertThrows(ResponseStatusException.class, () -> query.runs(0, null, null, null));
		assertThrows(ResponseStatusException.class, () -> query.runs(10, null, "x".repeat(129), null));
		assertThrows(ResponseStatusException.class, () -> query.runs(10, null, null, Phase.Checking));
		when(repository.latestTrial("missing")).thenReturn(Optional.empty());
		assertEquals(HttpStatus.NOT_FOUND,
				assertThrows(ResponseStatusException.class, () -> query.trial("missing")).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND,
				assertThrows(ResponseStatusException.class, () -> service.create("missing", today, today))
					.getStatusCode());
	}

}

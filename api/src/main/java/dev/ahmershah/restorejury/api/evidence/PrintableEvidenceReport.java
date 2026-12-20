package dev.ahmershah.restorejury.api.evidence;

import dev.ahmershah.restorejury.core.RunEvidence;
import org.springframework.web.util.HtmlUtils;

final class PrintableEvidenceReport {

	private PrintableEvidenceReport() {
	}

	static String render(EvidenceReport.Report report, String nonce) {
		var trial = report.trial();
		var html = new StringBuilder(
				"""
						<!doctype html><html lang="en"><head><meta charset="utf-8">
						<meta name="viewport" content="width=device-width, initial-scale=1">
						<title>RestoreJury evidence report</title><style nonce="%s">
						body{font:15px/1.55 system-ui,sans-serif;color:#20252a;margin:32px auto;max-width:900px;padding:0 20px}
						h1{font-size:32px;line-height:1.2;margin-bottom:8px}h2{font-size:20px}h3{margin-bottom:6px}
						article{border-top:1px solid #bbb;padding:16px 0;overflow-wrap:anywhere}
						dt{font-weight:600}dd{margin:0 0 8px}table{width:100%%;border-collapse:collapse}td,th{text-align:left;
						padding:8px;border-bottom:1px solid #ccc;vertical-align:top}code{overflow-wrap:anywhere}h1,h2{user-select:none}
						::selection{background:#d6f0df;color:#152c23}@media print{body{margin:0;padding:0;max-width:none;font-size:11pt}
						h2,h3{break-after:avoid}tr{break-inside:avoid}thead{display:table-header-group}}
						</style></head><body><header><p>RestoreJury / Recovery evidence</p><h1>%s</h1>
						<p>%s · %s %s · %s to %s (UTC, inclusive)</p><p>Trial UID: %s · Generated: %s</p></header>
						<h2>Verdict summary</h2><p>Passed: %d · Failed: %d · Error: %d</p>
						<h2>Evidence integrity</h2><p>Chain verification: %s (%d total records)</p><p>Head: <code>%s</code></p>
						<h2>Recorded runs</h2>
						"""
					.formatted(nonce, escape(trial.name()), escape(trial.namespace()), escape(trial.engine()),
							escape(trial.engineVersion()), report.from(), report.to(), escape(trial.uid()),
							report.generatedAt(), report.passed(), report.failed(), report.errors(),
							report.chain().valid() ? "Valid" : "Invalid", report.chain().entries(),
							escape(report.chain().headHash())));
		if (report.entries().isEmpty()) {
			html.append("<p>No completed runs in this date range.</p>");
		}
		for (var entry : report.entries()) {
			RunEvidence run = entry.evidence();
			html.append("<article><h3>%s · %s</h3><p>%s</p><dl>".formatted(run.verdict(), escape(run.runName()),
					escape(run.reason())));
			detail(html, "Run ID", run.id());
			detail(html, "Trial generation", run.trial().generation());
			detail(html, "Engine", run.trial().engine() + " " + run.trial().engineVersion());
			detail(html, "Started", run.startedAt());
			detail(html, "Finished", run.finishedAt());
			detail(html, "Recovery time (ms)", RunEvidence.recoveryTimeMillis(run));
			detail(html, "Data age (seconds)", run.dataAge() == null ? null : run.dataAge().seconds());
			detail(html, "Newest data", run.dataAge() == null ? null : run.dataAge().newestDataAt());
			run.phaseDurationsMillis().forEach((phase, duration) -> detail(html, phase + " (ms)", duration));
			detail(html, "Chain record", entry.chainIndex());
			detail(html, "Previous hash", entry.previousHash());
			detail(html, "Evidence hash", entry.evidenceHash());
			html.append("</dl><h3>Checks</h3>");
			if (run.checks().isEmpty()) {
				html.append("<p>No recorded checks.</p>");
			}
			else {
				html.append("<table><thead><tr><th scope=\"col\">Name</th><th scope=\"col\">Verdict</th>"
						+ "<th scope=\"col\">Reason</th><th scope=\"col\">Time (ms)</th></tr></thead><tbody>");
				for (var check : run.checks()) {
					html.append("<tr><td>%s</td><td>%s</td><td>%s</td><td>%d</td></tr>".formatted(escape(check.name()),
							check.phase(), escape(check.reason()), check.durationMillis()));
				}
				html.append("</tbody></table>");
			}
			if (!run.events().isEmpty()) {
				html.append("<h3>Activity log</h3><ol>");
				for (var event : run.events()) {
					html.append("<li>%s · %s · %s</li>".formatted(escape(event.occurredAt()), event.phase(),
							escape(event.message())));
				}
				html.append("</ol>");
			}
			html.append("</article>");
		}
		return html.append("</body></html>").toString();
	}

	private static void detail(StringBuilder html, String name, Object value) {
		html.append("<dt>%s</dt><dd>%s</dd>".formatted(escape(name), escape(value)));
	}

	private static String escape(Object value) {
		return value == null ? "Unavailable" : HtmlUtils.htmlEscape(value.toString());
	}

}

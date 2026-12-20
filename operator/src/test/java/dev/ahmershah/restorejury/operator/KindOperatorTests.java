package dev.ahmershah.restorejury.operator;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters;
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026;
import com.sun.net.httpserver.HttpServer;
import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.core.RunEvidence;
import dev.ahmershah.restorejury.operator.reconcile.RestoreTrialReconciler;
import dev.ahmershah.restorejury.operator.resources.RestoreTrial;
import dev.ahmershah.restorejury.operator.resources.TrialRun;
import dev.ahmershah.restorejury.operator.resources.TrialSpec;
import dev.ahmershah.restorejury.operator.workspace.RunWorkspace;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "RESTOREJURY_KIND_TEST", matches = "true")
class KindOperatorTests {

	@Test
	void runsGoodAndCorruptBackupsAndResumesCleanup() throws Exception {
		byte[] dump = "CREATE TABLE accounts (id integer); INSERT INTO accounts VALUES (7);"
			.getBytes(StandardCharsets.UTF_8);
		String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(dump));
		var configuration = StreamingAeadConfig2026.get();
		var keyset = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, configuration);
		var encrypted = new ByteArrayOutputStream();
		try (var stream = keyset.getPrimitive(configuration, StreamingAead.class)
			.newEncryptingStream(encrypted, new byte[0]); var gzip = new GZIPOutputStream(stream)) {
			gzip.write(dump);
		}
		byte[] encoded = encrypted.toByteArray();
		byte[] truncated = Arrays.copyOf(encoded, encoded.length - 8);
		String encodedChecksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded));
		String truncatedChecksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(truncated));
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var recorded = new ConcurrentHashMap<UUID, RunEvidence>();
		String token = UUID.randomUUID().toString();
		server.createContext("/internal/v1/evidence", exchange -> {
			if (!("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
				exchange.sendResponseHeaders(401, -1);
			}
			else {
				var evidence = new KubernetesSerialization().unmarshal(exchange.getRequestBody(), RunEvidence.class);
				var previous = recorded.putIfAbsent(evidence.id(), evidence);
				exchange.sendResponseHeaders(previous == null ? 201 : previous.equals(evidence) ? 204 : 409, -1);
			}
			exchange.close();
		});
		server.createContext("/", exchange -> {
			byte[] body = switch (exchange.getRequestURI().getPath()) {
				case "/backups/encoded.dump" -> encoded;
				case "/backups/truncated.dump" -> truncated;
				default -> dump;
			};
			exchange.sendResponseHeaders(200, body.length);
			try (var output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		server.start();
		String namespace = "fixture-" + UUID.randomUUID();
		String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
		try (KubernetesClient client = new KubernetesClientBuilder().build()) {
			client.resource(new NamespaceBuilder().withNewMetadata().withName(namespace).endMetadata().build())
				.create();
			try {
				client
					.resource(new SecretBuilder().withNewMetadata()
						.withName("reader")
						.withNamespace(namespace)
						.endMetadata()
						.addToStringData("AWS_ACCESS_KEY_ID", "fixture-access")
						.addToStringData("AWS_SECRET_ACCESS_KEY", "fixture-secret")
						.build())
					.create();
				createKeysetSecret(client, namespace, "decrypt-key", keyset);
				createKeysetSecret(client, namespace, "wrong-key",
						KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, configuration));
				rejectSpoofedRun(client, namespace, spec(endpoint, checksum));
				TrialRun interrupted = interruptedRun(client, namespace, spec(endpoint, checksum));
				try (var context = new SpringApplicationBuilder(OperatorApplication.class)
					.properties("restorejury.namespace=" + namespace, "spring.main.banner-mode=off",
							"restorejury.evidence.endpoint=" + endpoint + "/internal/v1/evidence",
							"restorejury.evidence.token=" + token)
					.run()) {
					assertNotNull(context);
					TrialRun resumed = client.resources(TrialRun.class)
						.inNamespace(namespace)
						.withName(interrupted.getMetadata().getName())
						.waitUntilCondition(run -> run != null && run.getStatus() != null
								&& run.getStatus().phase() == Phase.Passed, 240, TimeUnit.SECONDS);
					assertNull(client.namespaces().withName(RunWorkspace.namespaceName(resumed)).get());
					var encodedSource = new TrialSpec.BackupSource("backups", "encoded.dump", encodedChecksum,
							"us-east-1", endpoint, "reader", TrialSpec.Compression.Gzip, "decrypt-key");
					var plain = spec(endpoint, checksum);
					RestoreTrial good = createTrial(client, namespace, "good",
							new TrialSpec(encodedSource, plain.engine(), plain.engineVersion(), null, plain.checks(),
									300, null, null, plain.dataAgeQuery()));
					RestoreTrial bad = createTrial(client, namespace, "bad", spec(endpoint, "0".repeat(64)));
					TrialSpec postgres = spec(endpoint, checksum);
					RestoreTrial mysql = createTrial(client, namespace, "mysql",
							new TrialSpec(postgres.source(), TrialSpec.Engine.MySQL, "8.4", null, postgres.checks(),
									120, null, null, postgres.dataAgeQuery()));
					assertVerdict(client, good, Phase.Passed);
					assertVerdict(client, bad, Phase.Failed);
					assertVerdict(client, mysql, Phase.Passed);
					var wrongSource = new TrialSpec.BackupSource("backups", "encoded.dump", encodedChecksum,
							"us-east-1", endpoint, "reader", TrialSpec.Compression.Gzip, "wrong-key");
					var truncatedSource = new TrialSpec.BackupSource("backups", "truncated.dump", truncatedChecksum,
							"us-east-1", endpoint, "reader", TrialSpec.Compression.Gzip, "decrypt-key");
					assertInvalidEncodedBackup(client, namespace, "wrong-key", wrongSource, plain);
					assertInvalidEncodedBackup(client, namespace, "truncated", truncatedSource, plain);
					RestoreTrial wrongVersion = createTrial(client, namespace, "wrong-version",
							new TrialSpec(plain.source(), TrialSpec.Engine.PostgreSQL, "99", null, plain.checks(), 25));
					assertVerdict(client, wrongVersion, Phase.Error);
					assertEquals(7, recorded.size());
					var activity = recorded.values()
						.stream()
						.filter(evidence -> evidence.trial().name().equals("good"))
						.findFirst()
						.orElseThrow()
						.events();
					assertEquals(List.of(Phase.Pending, Phase.Fetching, Phase.Restoring, Phase.Checking, Phase.Cleaning,
							Phase.Passed), activity.stream().map(RunEvidence.Event::phase).toList());
				}
			}
			finally {
				client.namespaces().withName(namespace).delete();
			}
		}
		finally {
			server.stop(0);
		}
	}

	private void createKeysetSecret(KubernetesClient client, String namespace, String name, KeysetHandle keyset)
			throws Exception {
		client
			.resource(new SecretBuilder().withNewMetadata()
				.withName(name)
				.withNamespace(namespace)
				.endMetadata()
				.addToStringData("tink-keyset.json",
						TinkJsonProtoKeysetFormat.serializeKeyset(keyset, StreamingAeadConfig2026.get(),
								InsecureSecretKeyAccess.get()))
				.build())
			.create();
	}

	private void assertInvalidEncodedBackup(KubernetesClient client, String namespace, String name,
			TrialSpec.BackupSource source, TrialSpec plain) {
		RestoreTrial trial = createTrial(client, namespace, name,
				new TrialSpec(source, plain.engine(), plain.engineVersion(), null, plain.checks(), 300));
		assertEquals("Encrypted backup authentication failed",
				assertVerdict(client, trial, Phase.Failed).getStatus().reason());
	}

	private void rejectSpoofedRun(KubernetesClient client, String namespace, TrialSpec spec) {
		RestoreTrial trial = createTrial(client, namespace, "spoof-test", spec);
		TrialRun spoof = new TrialRun();
		spoof.getMetadata().setNamespace(namespace);
		spoof.getMetadata()
			.setName("trial-" + trial.getMetadata().getUid() + "-" + trial.getMetadata().getGeneration());
		spoof.setSpec(new TrialRun.Spec(trial.getMetadata().getName(), trial.getMetadata().getUid(),
				trial.getMetadata().getGeneration(), spec));
		spoof = client.resource(spoof).create();
		try {
			assertThrows(IllegalStateException.class, () -> new RestoreTrialReconciler(client).reconcile(trial, null));
		}
		finally {
			client.resource(spoof).delete();
			client.resource(trial).delete();
		}
	}

	private TrialRun interruptedRun(KubernetesClient client, String namespace, TrialSpec spec) {
		TrialRun run = new TrialRun();
		run.getMetadata().setName("interrupted");
		run.getMetadata().setNamespace(namespace);
		run.setSpec(new TrialRun.Spec("fixture", "fixture-uid", 1, spec));
		run = client.resource(run).create();
		new RunWorkspace(client).open(run);
		run.setStatus(new TrialRun.Status(Phase.Cleaning, "All checks passed", Instant.now().toString(), null,
				Phase.Passed, List.of()));
		return client.resource(run).updateStatus();
	}

	private RestoreTrial createTrial(KubernetesClient client, String namespace, String name, TrialSpec spec) {
		RestoreTrial trial = new RestoreTrial();
		trial.getMetadata().setName(name);
		trial.getMetadata().setNamespace(namespace);
		trial.setSpec(spec);
		return client.resource(trial).create();
	}

	private TrialRun assertVerdict(KubernetesClient client, RestoreTrial trial, Phase expected) {
		RestoreTrial completed = client.resources(RestoreTrial.class)
			.inNamespace(trial.getMetadata().getNamespace())
			.withName(trial.getMetadata().getName())
			.waitUntilCondition(resource -> resource != null && resource.getStatus() != null
					&& resource.getStatus().lastPhase() != null && resource.getStatus().lastPhase().isTerminal(), 240,
					TimeUnit.SECONDS);
		assertEquals(expected, completed.getStatus().lastPhase());
		TrialRun run = client.resources(TrialRun.class)
			.inNamespace(trial.getMetadata().getNamespace())
			.withName(completed.getStatus().lastRunName())
			.require();
		assertEquals(expected, run.getStatus().verdict());
		assertTrue(run.getStatus().evidencePublished());
		assertNotNull(run.getStatus().finishedAt());
		assertNotNull(run.getStatus().phaseDurationsMillis().get("Fetching"));
		assertNotNull(run.getStatus().phaseDurationsMillis().get("Cleaning"));
		if (expected == Phase.Passed) {
			assertEquals(Instant.ofEpochSecond(7).toString(), run.getStatus().dataAge().newestDataAt());
			assertNotNull(run.getStatus().phaseDurationsMillis().get("Restoring"));
			assertNotNull(run.getStatus().phaseDurationsMillis().get("Checking"));
		}
		assertNull(client.namespaces().withName(RunWorkspace.namespaceName(run)).get());
		assertEquals(1,
				client.resources(TrialRun.class)
					.inNamespace(trial.getMetadata().getNamespace())
					.list()
					.getItems()
					.stream()
					.filter(item -> trial.getMetadata().getUid().equals(item.getSpec().trialUid()))
					.count());
		return run;
	}

	private TrialSpec spec(String endpoint, String checksum) {
		return new TrialSpec(
				new TrialSpec.BackupSource("backups", "fixture.dump", checksum, "us-east-1", endpoint, "reader"),
				TrialSpec.Engine.PostgreSQL, "18", null,
				List.of(new TrialSpec.SqlCheck("account", "SELECT id FROM accounts", "7")), 300, null, null,
				"SELECT MAX(id) FROM accounts");
	}

}

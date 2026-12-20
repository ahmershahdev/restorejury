package dev.ahmershah.restorejury.operator.evidence;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import dev.ahmershah.restorejury.core.RunEvidence;
import io.fabric8.kubernetes.client.utils.KubernetesSerialization;

public final class HttpEvidencePublisher implements EvidencePublisher, AutoCloseable {

	private final HttpClient client;

	private final URI endpoint;

	private final String token;

	private final KubernetesSerialization json = new KubernetesSerialization();

	public HttpEvidencePublisher(String endpoint, String token) {
		if (endpoint.isBlank() && token.isBlank()) {
			this.endpoint = null;
			this.token = null;
			this.client = null;
			return;
		}
		this.endpoint = URI.create(endpoint);
		if (this.endpoint.getHost() == null
				|| !("http".equals(this.endpoint.getScheme()) || "https".equals(this.endpoint.getScheme()))
				|| this.endpoint.getUserInfo() != null || this.endpoint.getFragment() != null
				|| this.endpoint.getQuery() != null || !token.matches("[A-Za-z0-9._~+/-]{32,}={0,2}")) {
			throw new IllegalArgumentException("Configure an HTTP(S) evidence endpoint and a high-entropy token");
		}
		this.token = token;
		this.client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER)
			.proxy(HttpClient.Builder.NO_PROXY)
			.build();
	}

	public boolean enabled() {
		return this.client != null;
	}

	@Override
	public void publish(RunEvidence evidence) throws IOException {
		var request = HttpRequest.newBuilder(this.endpoint)
			.timeout(Duration.ofSeconds(10))
			.header("Authorization", "Bearer " + this.token)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(this.json.asJson(evidence)))
			.build();
		try {
			int status = this.client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
			if (status != 201 && status != 204) {
				throw new IOException("Evidence publication rejected with HTTP " + status);
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Evidence publication interrupted", ex);
		}
	}

	@Override
	public void close() {
		if (this.client != null) {
			this.client.close();
		}
	}

}

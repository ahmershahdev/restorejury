package dev.ahmershah.restorejury.operator.backup;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.BackupSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mockStatic;

class S3BackupFetcherTests {

	private static final byte[] BACKUP = "test database dump".getBytes(StandardCharsets.UTF_8);

	@TempDir
	Path directory;

	private HttpServer server;

	private volatile int responseStatus = 200;

	private final AtomicReference<String> request = new AtomicReference<>();

	@BeforeEach
	void startServer() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", exchange -> {
			this.request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
			byte[] body = this.responseStatus == 200 ? BACKUP
					: "<Error><Code>AccessDenied</Code><Message>Denied</Message></Error>"
						.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(this.responseStatus, body.length);
			try (var output = exchange.getResponseBody()) {
				output.write(body);
			}
		});
		this.server.start();
	}

	@AfterEach
	void stopServer() {
		this.server.stop(0);
	}

	@Test
	void downloadsOnlyVerifiedBackup() throws Exception {
		Path destination = this.directory.resolve("backup.dump");
		String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(BACKUP));
		try (S3BackupFetcher fetcher = fetcher(checksum)) {
			fetcher.fetch(destination);
		}
		assertArrayEquals(BACKUP, Files.readAllBytes(destination));
		assertEquals("GET /backups/backup.dump", this.request.get());
		assertOnlyDestinationRemains();
	}

	@Test
	void rejectsCorruptionAndPreservesPreviousFile() throws IOException {
		Path destination = this.directory.resolve("backup.dump");
		Files.writeString(destination, "previous");
		try (S3BackupFetcher fetcher = fetcher("0".repeat(64))) {
			assertThrows(BackupIntegrityException.class, () -> fetcher.fetch(destination));
		}
		assertEquals("previous", Files.readString(destination));
		assertOnlyDestinationRemains();
	}

	@Test
	void storageFailureLeavesNoPartialBackup() throws IOException {
		this.responseStatus = 403;
		Path destination = this.directory.resolve("backup.dump");
		try (S3BackupFetcher fetcher = fetcher("0".repeat(64))) {
			assertThrows(S3Exception.class, () -> fetcher.fetch(destination));
		}
		assertFalse(Files.exists(destination));
		try (var files = Files.list(this.directory)) {
			assertEquals(0, files.count());
		}
	}

	@Test
	void boundsDownloadedObjectSizeAndCleansPartialFile() throws Exception {
		Path destination = this.directory.resolve("backup.dump");
		String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(BACKUP));
		try (S3BackupFetcher fetcher = fetcher(checksum)) {
			assertThrows(IOException.class, () -> fetcher.fetch(destination, BACKUP.length - 1));
		}
		assertFalse(Files.exists(destination));
		try (var files = Files.list(this.directory)) {
			assertEquals(0, files.count());
		}
	}

	@Test
	void constructsDefaultEndpointWithoutContactingStorageAndReportsUnavailableDigest() {
		var source = new BackupSource("backups", "backup.dump", "a".repeat(64), "us-east-1", null, "fixture");
		try (var fetcher = new S3BackupFetcher(source,
				StaticCredentialsProvider.create(AwsBasicCredentials.create("fixture-access", "fixture-secret")),
				Duration.ofSeconds(1))) {
			assertNull(this.request.get());
		}
		try (var digest = mockStatic(MessageDigest.class)) {
			digest.when(() -> MessageDigest.getInstance("SHA-256")).thenThrow(new NoSuchAlgorithmException("fixture"));
			assertThrows(IllegalStateException.class, S3BackupFetcher::sha256);
		}
	}

	private void assertOnlyDestinationRemains() throws IOException {
		try (var files = Files.list(this.directory)) {
			assertEquals(1, files.count());
		}
	}

	private S3BackupFetcher fetcher(String checksum) {
		BackupSource source = new BackupSource("backups", "backup.dump", checksum, "us-east-1",
				"http://127.0.0.1:" + this.server.getAddress().getPort(), "fixture");
		return new S3BackupFetcher(source,
				StaticCredentialsProvider.create(AwsBasicCredentials.create("fixture-access", "fixture-secret")),
				Duration.ofSeconds(10));
	}

}

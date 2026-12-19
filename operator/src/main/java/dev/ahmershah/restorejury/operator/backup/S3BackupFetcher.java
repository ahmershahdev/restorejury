package dev.ahmershah.restorejury.operator.backup;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

import dev.ahmershah.restorejury.operator.resources.TrialSpec.BackupSource;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

public final class S3BackupFetcher implements AutoCloseable {

	private final BackupSource source;

	private final S3Client client;

	public S3BackupFetcher(BackupSource source, AwsCredentialsProvider credentials, Duration timeout) {
		this.source = source;
		S3ClientBuilder builder = S3Client.builder()
			.region(Region.of(source.region()))
			.credentialsProvider(credentials)
			.overrideConfiguration(config -> config.apiCallTimeout(timeout));
		if (source.endpoint() != null) {
			builder.endpointOverride(URI.create(source.endpoint())).forcePathStyle(true);
		}
		this.client = builder.build();
	}

	public void fetch(Path destination) throws IOException {
		fetch(destination, Long.MAX_VALUE);
	}

	public void fetch(Path destination, long maximumBytes) throws IOException {
		Path target = destination.toAbsolutePath();
		Path temporary = Files.createTempFile(target.getParent(), ".restorejury-", ".part");
		try {
			MessageDigest digest = sha256();
			GetObjectRequest request = GetObjectRequest.builder()
				.bucket(this.source.bucket())
				.key(this.source.key())
				.build();
			try (var response = this.client.getObject(request);
					var input = new DigestInputStream(response, digest);
					var output = Files.newOutputStream(temporary)) {
				byte[] buffer = new byte[64 * 1024];
				long remaining = maximumBytes;
				int count;
				while ((count = input.read(buffer)) != -1) {
					if (count > remaining) {
						throw new IOException("Backup exceeds workspace storage limit");
					}
					output.write(buffer, 0, count);
					remaining -= count;
				}
			}
			if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(this.source.sha256())) {
				throw new BackupIntegrityException();
			}
			Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		}
		finally {
			Files.deleteIfExists(temporary);
		}
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("JVM does not support SHA-256", ex);
		}
	}

	@Override
	public void close() {
		this.client.close();
	}

}

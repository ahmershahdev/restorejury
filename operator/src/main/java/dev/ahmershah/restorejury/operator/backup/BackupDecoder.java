package dev.ahmershah.restorejury.operator.backup;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.BackupSource;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.Compression;

public final class BackupDecoder {

	private BackupDecoder() {
	}

	public record Decoded(Path file, String checksum) {
	}

	public static Decoded decode(Path raw, BackupSource source, String keyset, long maximumBytes, Duration timeout)
			throws IOException {
		long deadline = System.nanoTime() + timeout.toNanos();
		Decoded backup = new Decoded(raw, source.sha256());
		if (source.encryptionSecret() != null) {
			StreamingAead aead = keyset(keyset);
			try (var input = Files.newInputStream(raw); var decrypted = decrypt(aead, input)) {
				backup = copy(decrypted, raw.resolveSibling("decrypted.dump"), maximumBytes, deadline, true);
			}
		}
		if (source.compression() == Compression.Gzip) {
			try (var file = Files.newInputStream(backup.file()); var gzip = new GZIPInputStream(file)) {
				backup = copy(gzip, raw.resolveSibling("decoded.dump"), maximumBytes, deadline, false);
			}
			catch (ZipException | EOFException ex) {
				throw new BackupIntegrityException("Compressed backup is invalid or truncated");
			}
		}
		return backup;
	}

	private static StreamingAead keyset(String keyset) throws IOException {
		if (keyset == null || keyset.isBlank()) {
			throw new IOException("Encryption keyset Secret is missing");
		}
		try {
			var configuration = StreamingAeadConfig2026.get();
			return TinkJsonProtoKeysetFormat.parseKeyset(keyset, configuration, InsecureSecretKeyAccess.get())
				.getPrimitive(configuration, StreamingAead.class);
		}
		catch (GeneralSecurityException ex) {
			throw new IOException("Encryption keyset Secret is invalid");
		}
	}

	private static InputStream decrypt(StreamingAead aead, InputStream input) throws IOException {
		try {
			return aead.newDecryptingStream(input, new byte[0]);
		}
		catch (GeneralSecurityException | IOException ex) {
			throw new BackupIntegrityException("Encrypted backup authentication failed");
		}
	}

	private static Decoded copy(InputStream input, Path target, long maximumBytes, long deadline, boolean encrypted)
			throws IOException {
		var digest = S3BackupFetcher.sha256();
		Files.createFile(target);
		try (var output = new DigestOutputStream(Files.newOutputStream(target, StandardOpenOption.WRITE), digest)) {
			byte[] buffer = new byte[64 * 1024];
			long remaining = maximumBytes;
			while (true) {
				int count = read(input, buffer, encrypted);
				if (count == -1) {
					break;
				}
				if (count > remaining || System.nanoTime() - deadline >= 0) {
					throw new IOException("Decoded backup exceeds workspace storage or time limit");
				}
				output.write(buffer, 0, count);
				remaining -= count;
			}
		}
		catch (IOException | RuntimeException ex) {
			try {
				Files.deleteIfExists(target);
			}
			catch (IOException cleanup) {
				ex.addSuppressed(cleanup);
			}
			throw ex;
		}
		return new Decoded(target, HexFormat.of().formatHex(digest.digest()));
	}

	private static int read(InputStream input, byte[] buffer, boolean encrypted) throws IOException {
		try {
			return input.read(buffer);
		}
		catch (IOException ex) {
			if (encrypted) {
				throw new BackupIntegrityException("Encrypted backup authentication failed");
			}
			throw ex;
		}
	}

}

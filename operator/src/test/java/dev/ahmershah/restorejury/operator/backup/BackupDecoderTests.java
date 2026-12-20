package dev.ahmershah.restorejury.operator.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.GZIPOutputStream;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters;
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.BackupSource;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.Compression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BackupDecoderTests {

	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	@TempDir
	Path directory;

	@Test
	void authenticatesMultipleSegmentsAndDecompressesBeforeStaging() throws Exception {
		byte[] plaintext = new byte[2 * 1024 * 1024];
		new SecureRandom().nextBytes(plaintext);
		Path raw = this.directory.resolve("backup.dump");
		var configuration = StreamingAeadConfig2026.get();
		var keyset = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, configuration);
		var primitive = keyset.getPrimitive(configuration, StreamingAead.class);
		try (var encrypted = primitive.newEncryptingStream(Files.newOutputStream(raw), new byte[0]);
				var compressed = new GZIPOutputStream(encrypted)) {
			compressed.write(plaintext);
		}
		String keysetJson = TinkJsonProtoKeysetFormat.serializeKeyset(keyset, configuration,
				InsecureSecretKeyAccess.get());
		var source = source(Compression.Gzip, "keyset");
		var decoded = BackupDecoder.decode(raw, source, keysetJson, 3 * 1024 * 1024, TIMEOUT);
		assertArrayEquals(plaintext, Files.readAllBytes(decoded.file()));
		assertEquals(HexFormat.of().formatHex(S3BackupFetcher.sha256().digest(plaintext)), decoded.checksum());
	}

	@Test
	void rejectsTruncatedGzipAndBoundsExpandedStorage() throws Exception {
		Path raw = this.directory.resolve("backup.dump");
		try (var gzip = new GZIPOutputStream(Files.newOutputStream(raw))) {
			gzip.write(new byte[1024]);
		}
		var source = source(Compression.Gzip, null);
		assertThrows(IOException.class, () -> BackupDecoder.decode(raw, source, null, 10, TIMEOUT));
		assertFalse(Files.exists(this.directory.resolve("decoded.dump")));
		byte[] compressed = Files.readAllBytes(raw);
		Files.write(raw, Arrays.copyOf(compressed, compressed.length - 2));
		assertThrows(BackupIntegrityException.class, () -> BackupDecoder.decode(raw, source, null, 2048, TIMEOUT));
		assertFalse(Files.exists(this.directory.resolve("decoded.dump")));
	}

	@Test
	void rejectsWrongEncryptionKeyAndRemovesPartialPlaintext() throws Exception {
		Path raw = this.directory.resolve("backup.dump");
		var configuration = StreamingAeadConfig2026.get();
		var original = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, configuration);
		var other = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB, configuration);
		try (var encrypted = original.getPrimitive(configuration, StreamingAead.class)
			.newEncryptingStream(Files.newOutputStream(raw), new byte[0])) {
			encrypted.write(new byte[128]);
		}
		String wrongKey = TinkJsonProtoKeysetFormat.serializeKeyset(other, configuration,
				InsecureSecretKeyAccess.get());
		assertThrows(BackupIntegrityException.class,
				() -> BackupDecoder.decode(raw, source(Compression.None, "keyset"), wrongKey, 1024, TIMEOUT));
		assertFalse(Files.exists(this.directory.resolve("decrypted.dump")));
	}

	@Test
	void rejectsMissingInvalidKeysAndExpiredDecodingDeadline() throws Exception {
		Path raw = this.directory.resolve("backup.dump");
		try (var gzip = new GZIPOutputStream(Files.newOutputStream(raw))) {
			gzip.write(new byte[128]);
		}
		var encrypted = source(Compression.None, "keyset");
		for (String keyset : new String[] { null, " ", "{}" }) {
			assertThrows(IOException.class, () -> BackupDecoder.decode(raw, encrypted, keyset, 1024, TIMEOUT));
		}
		assertThrows(IOException.class,
				() -> BackupDecoder.decode(raw, source(Compression.Gzip, null), null, 1024, Duration.ZERO));
		assertFalse(Files.exists(this.directory.resolve("decoded.dump")));
	}

	private static BackupSource source(Compression compression, String key) {
		return new BackupSource("backups", "fixture", "a".repeat(64), "us-east-1", null, "reader", compression, key);
	}

}

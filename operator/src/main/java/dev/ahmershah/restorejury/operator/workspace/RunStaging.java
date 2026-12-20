package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

import dev.ahmershah.restorejury.operator.resources.TrialRun;

final class RunStaging {

	private RunStaging() {
	}

	static Path create(TrialRun run) throws IOException {
		return Files.createTempDirectory(prefix(run));
	}

	static void remove(TrialRun run) throws IOException {
		try (var directories = Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")),
				prefix(run) + "*")) {
			for (Path directory : directories) {
				remove(directory);
			}
		}
	}

	static void remove(Path directory) throws IOException {
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Unexpected staging directory");
		}
		Files.deleteIfExists(directory.resolve("backup.dump"));
		Files.deleteIfExists(directory.resolve("decrypted.dump"));
		Files.deleteIfExists(directory.resolve("decoded.dump"));
		try (var parts = Files.newDirectoryStream(directory, ".restorejury-*.part")) {
			for (Path part : parts) {
				Files.deleteIfExists(part);
			}
		}
		Files.delete(directory);
	}

	private static String prefix(TrialRun run) {
		return "restorejury-" + UUID.fromString(run.getMetadata().getUid()) + "-";
	}

}

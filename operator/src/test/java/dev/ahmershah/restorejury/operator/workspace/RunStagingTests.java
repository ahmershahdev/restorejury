package dev.ahmershah.restorejury.operator.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.UUID;

import dev.ahmershah.restorejury.operator.resources.TrialRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RunStagingTests {

	@TempDir
	Path directory;

	@Test
	void refusesUnexpectedStagingFiles() throws Exception {
		Path file = Files.writeString(this.directory.resolve("backup.dump"), "fixture");
		assertThrows(IOException.class, () -> RunStaging.remove(file));
		assertTrue(Files.exists(file));
	}

	@Test
	void removesFilesLeftByAnInterruptedFetchForOnlyTheAffectedRun() throws Exception {
		TrialRun run = run();
		var abandoned = RunStaging.create(run);
		Files.writeString(abandoned.resolve("backup.dump"), "fixture");
		Files.writeString(abandoned.resolve("decrypted.dump"), "fixture");
		Files.writeString(abandoned.resolve("decoded.dump"), "fixture");
		Files.writeString(abandoned.resolve(".restorejury-interrupted.part"), "fixture");
		TrialRun other = run();
		var unrelated = RunStaging.create(other);
		try {
			RunStaging.remove(run);
			RunStaging.remove(run);
			assertFalse(Files.exists(abandoned));
			assertTrue(Files.isDirectory(unrelated));
		}
		finally {
			RunStaging.remove(other);
			RunStaging.remove(run);
		}
	}

	private TrialRun run() {
		TrialRun run = new TrialRun();
		run.getMetadata().setUid(UUID.randomUUID().toString());
		return run;
	}

}

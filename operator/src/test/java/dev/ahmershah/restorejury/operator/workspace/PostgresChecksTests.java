package dev.ahmershah.restorejury.operator.workspace;

import java.io.IOException;
import java.time.Instant;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.SqlCheck;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PostgresChecksTests {

	private final SqlCheck check = new SqlCheck("count", "SELECT count(*) FROM accounts", "2");

	@Test
	void distinguishesMismatchFromInfrastructureError() {
		assertEquals(Phase.Passed, evaluate(0, "2\n", ""));
		assertEquals(Phase.Failed, evaluate(0, "3\n", ""));
		assertEquals(Phase.Failed, evaluate(3, "", "ERROR:  42P01"));
		assertEquals(Phase.Failed, evaluate(3, "", "ERROR:  42703"));
		assertEquals(Phase.Failed, evaluate(3, "", "ERROR:  22000"));
		assertEquals(Phase.Failed, evaluate(3, "", "ERROR:  23505"));
		assertEquals(Phase.Passed, evaluate(0, "2", ""));
		assertEquals(Phase.Error, evaluate(3, "", "ERROR:  42501"));
		assertEquals(Phase.Error, evaluate(3, "", "ERROR:  57014"));
		assertEquals(Phase.Error, evaluate(2, "", "connection lost"));
	}

	@Test
	void requiresExactlyOneValidUnixTimestamp() throws IOException {
		assertEquals(Instant.ofEpochSecond(1700000000),
				DatabaseWorkspace.readTimestamp(new PodCommands.Result(0, "1700000000\n", "")));
		assertThrows(IOException.class, () -> DatabaseWorkspace.readTimestamp(new PodCommands.Result(0, "1\n2\n", "")));
		assertThrows(IOException.class, () -> DatabaseWorkspace.readTimestamp(new PodCommands.Result(0, "NULL\n", "")));
		assertThrows(IOException.class, () -> DatabaseWorkspace.readTimestamp(new PodCommands.Result(1, "", "denied")));
		assertThrows(IOException.class,
				() -> DatabaseWorkspace.readTimestamp(new PodCommands.Result(0, "-62135596801", "")));
	}

	private Phase evaluate(int code, String output, String error) {
		return PostgresChecks.evaluate(this.check, new PodCommands.Result(code, output, error), 1).phase();
	}

}

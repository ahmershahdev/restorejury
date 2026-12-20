package dev.ahmershah.restorejury.operator.workspace;

import dev.ahmershah.restorejury.core.Phase;
import dev.ahmershah.restorejury.operator.resources.TrialSpec.SqlCheck;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PostgresChecksTests {

	private final SqlCheck check = new SqlCheck("count", "SELECT count(*) FROM accounts", "2");

	@Test
	void distinguishesMismatchFromInfrastructureError() {
		assertEquals(Phase.Passed, evaluate(0, "2\n", ""));
		assertEquals(Phase.Failed, evaluate(0, "3\n", ""));
		assertEquals(Phase.Failed, evaluate(3, "", "ERROR:  42P01"));
		assertEquals(Phase.Error, evaluate(3, "", "ERROR:  42501"));
		assertEquals(Phase.Error, evaluate(3, "", "ERROR:  57014"));
		assertEquals(Phase.Error, evaluate(2, "", "connection lost"));
	}

	private Phase evaluate(int code, String output, String error) {
		return PostgresChecks.evaluate(this.check, new PodCommands.Result(code, output, error), 1).phase();
	}

}

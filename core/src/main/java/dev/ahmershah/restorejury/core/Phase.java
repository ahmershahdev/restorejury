package dev.ahmershah.restorejury.core;

public enum Phase {

	Pending, Fetching, Restoring, Checking, Cleaning, Passed, Failed, Error;

	public boolean isTerminal() {
		return this == Passed || this == Failed || this == Error;
	}

}

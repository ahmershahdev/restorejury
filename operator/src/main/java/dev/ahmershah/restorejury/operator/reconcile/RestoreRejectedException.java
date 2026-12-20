package dev.ahmershah.restorejury.operator.reconcile;

import java.io.IOException;

public class RestoreRejectedException extends IOException {

	public RestoreRejectedException(String reason) {
		super(reason);
	}

}

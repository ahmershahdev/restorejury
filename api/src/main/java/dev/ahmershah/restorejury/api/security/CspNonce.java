package dev.ahmershah.restorejury.api.security;

import java.security.SecureRandom;
import java.util.Base64;

public final class CspNonce {

	private static final SecureRandom RANDOM = new SecureRandom();

	private CspNonce() {
	}

	public static String create() {
		byte[] bytes = new byte[16];
		RANDOM.nextBytes(bytes);
		return Base64.getEncoder().encodeToString(bytes);
	}

}

package dev.ahmershah.restorejury.api.evidence;

import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

final class EvidenceCursor {

	private EvidenceCursor() {
	}

	record Run(String finishedAt, UUID id) {
		Run {
			Instant instant = Instant.parse(finishedAt);
			if (instant.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
					|| instant.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z"))) {
				throw new IllegalArgumentException("Cursor timestamp outside supported range");
			}
			Objects.requireNonNull(id);
		}
	}

	record Trial(String namespace, String name, String uid) {
		Trial {
			Objects.requireNonNull(namespace);
			Objects.requireNonNull(name);
			Objects.requireNonNull(uid);
		}
	}

	static String encode(JsonMapper json, Object cursor) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(cursor));
	}

	static <T> T decode(JsonMapper json, String cursor, Class<T> type) {
		if (cursor == null) {
			return null;
		}
		try {
			if (cursor.length() > 1024) {
				throw new IllegalArgumentException("Cursor too long");
			}
			T decoded = json.readValue(Base64.getUrlDecoder().decode(cursor), type);
			if (decoded == null) {
				throw new IllegalArgumentException("Empty cursor");
			}
			return decoded;
		}
		catch (JacksonException | IllegalArgumentException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid cursor");
		}
	}

}

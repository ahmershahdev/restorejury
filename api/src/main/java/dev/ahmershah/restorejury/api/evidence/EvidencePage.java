package dev.ahmershah.restorejury.api.evidence;

import java.util.List;
import java.util.function.Function;

public record EvidencePage<T>(List<T> items, String nextCursor) {

	public <R> EvidencePage<R> map(Function<T, R> mapper) {
		return new EvidencePage<>(this.items.stream().map(mapper).toList(), this.nextCursor);
	}

}

package dev.ahmershah.restorejury.api.security;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

final class TokenBuckets {

	private static final long MINUTE = Duration.ofMinutes(1).toNanos();

	private static final long IDLE = Duration.ofMinutes(2).toNanos();

	private static final long PRUNE_INTERVAL = Duration.ofSeconds(1).toNanos();

	private final Map<String, Bucket> buckets = new HashMap<>();

	private final int maximumClients;

	private final LongSupplier clock;

	private long lastPrune;

	TokenBuckets(int maximumClients, LongSupplier clock) {
		this.maximumClients = maximumClients;
		this.clock = clock;
		this.lastPrune = clock.getAsLong();
	}

	synchronized long retryAfter(String key, Policy policy) {
		long now = this.clock.getAsLong();
		Bucket previous = this.buckets.get(key);
		if (previous == null) {
			if (this.buckets.size() >= this.maximumClients && now - this.lastPrune >= PRUNE_INTERVAL) {
				this.buckets.values().removeIf(bucket -> now - bucket.updated() >= IDLE);
				this.lastPrune = now;
			}
			if (this.buckets.size() >= this.maximumClients) {
				return 60;
			}
			previous = new Bucket(policy.burst(), now);
		}
		double tokens = Math.min(policy.burst(),
				previous.tokens() + Math.max(0, now - previous.updated()) * ((double) policy.perMinute() / MINUTE));
		if (tokens >= 1) {
			this.buckets.put(key, new Bucket(tokens - 1, now));
			return 0;
		}
		this.buckets.put(key, new Bucket(tokens, now));
		return Math.max(1, (long) Math.ceil((1 - tokens) * 60 / policy.perMinute()));
	}

	record Policy(int perMinute, int burst) {
		Policy {
			if (perMinute < 1 || perMinute > 100_000 || burst < 1 || burst > perMinute) {
				throw new IllegalArgumentException("Rate limit must be positive with a bounded burst");
			}
		}
	}

	private record Bucket(double tokens, long updated) {
	}

}

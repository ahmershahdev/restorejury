package dev.ahmershah.restorejury.operator.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.fabric8.kubernetes.client.dsl.PodResource;

final class PodCommands {

	private final PodResource pod;

	PodCommands(PodResource pod) {
		this.pod = pod;
	}

	Result execute(Duration timeout, String... command) throws IOException {
		var output = new BoundedOutput();
		var error = new BoundedOutput();
		try (var watch = this.pod.inContainer(PostgresPod.NAME)
			.writingOutput(output)
			.writingError(error)
			.exec(command)) {
			int code = watch.exitCode().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
			return new Result(code, output.toString(StandardCharsets.UTF_8), error.toString(StandardCharsets.UTF_8),
					output.truncated || error.truncated);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("Database command interrupted", ex);
		}
		catch (ExecutionException | TimeoutException ex) {
			throw new IOException("Database command could not complete", ex);
		}
	}

	record Result(int code, String output, String error, boolean truncated) {
	}

	private static class BoundedOutput extends ByteArrayOutputStream {

		private static final int LIMIT = 64 * 1024;

		private boolean truncated;

		@Override
		public synchronized void write(byte[] bytes, int offset, int length) {
			int accepted = Math.min(length, LIMIT - this.count);
			this.truncated |= accepted != length;
			super.write(bytes, offset, accepted);
		}

		@Override
		public synchronized void write(int value) {
			if (this.count < LIMIT) {
				super.write(value);
			}
			else {
				this.truncated = true;
			}
		}

	}

}

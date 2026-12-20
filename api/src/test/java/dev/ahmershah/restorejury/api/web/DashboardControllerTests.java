package dev.ahmershah.restorejury.api.web;

import java.net.URL;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DashboardControllerTests {

	@Test
	void reportsMissingDashboardAndPublicAssets() {
		var controller = new DashboardController();
		var thread = Thread.currentThread();
		ClassLoader original = thread.getContextClassLoader();
		thread.setContextClassLoader(new ClassLoader(original) {
			@Override
			public URL getResource(String name) {
				return name.startsWith("web/") ? null : super.getResource(name);
			}
		});
		try {
			assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
					() -> controller.dashboard(new MockHttpServletRequest()))
				.getStatusCode());
			var request = new MockHttpServletRequest();
			request.setServletPath("/favicon.svg");
			assertEquals(HttpStatus.NOT_FOUND,
					assertThrows(ResponseStatusException.class, () -> controller.publicFile(request)).getStatusCode());
		}
		finally {
			thread.setContextClassLoader(original);
		}
	}

}

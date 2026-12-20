package dev.ahmershah.restorejury.operator;

import dev.ahmershah.restorejury.operator.evidence.HttpEvidencePublisher;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.javaoperatorsdk.operator.Operator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true, https = false)
class OperatorApplicationTests {

	KubernetesClient client;

	@Test
	void startsOperatorAndKeepsTheProcessAlive() {
		var context = mock(ConfigurableApplicationContext.class);
		var operator = mock(Operator.class);
		when(context.getBean(Operator.class)).thenReturn(operator);
		try (var spring = mockStatic(SpringApplication.class)) {
			spring.when(() -> SpringApplication.run(OperatorApplication.class, "--fixture")).thenReturn(context);
			OperatorApplication.main(new String[] { "--fixture" });
			verify(operator).keepAlive();
		}
	}

	@Test
	void registersOperatorWithoutOptionalEvidencePublisher() {
		try (var publisher = new HttpEvidencePublisher("", "")) {
			var operator = new OperatorApplication().operator(this.client, publisher, "fixture");
			assertNotNull(operator);
		}
	}

}

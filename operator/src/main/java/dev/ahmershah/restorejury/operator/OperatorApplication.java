package dev.ahmershah.restorejury.operator;

import java.time.Clock;

import dev.ahmershah.restorejury.operator.evidence.HttpEvidencePublisher;
import dev.ahmershah.restorejury.operator.reconcile.RestoreTrialReconciler;
import dev.ahmershah.restorejury.operator.reconcile.TrialRunReconciler;
import dev.ahmershah.restorejury.operator.workspace.MysqlRestore;
import dev.ahmershah.restorejury.operator.workspace.PostgresRestore;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.javaoperatorsdk.operator.Operator;
import io.javaoperatorsdk.operator.api.config.LeaderElectionConfigurationBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class OperatorApplication {

	public static void main(String[] args) {
		SpringApplication.run(OperatorApplication.class, args).getBean(Operator.class).keepAlive();
	}

	@Bean(destroyMethod = "close")
	KubernetesClient kubernetesClient() {
		return new KubernetesClientBuilder().build();
	}

	@Bean(initMethod = "start", destroyMethod = "stop")
	Operator operator(KubernetesClient client, HttpEvidencePublisher publisher,
			@Value("${restorejury.namespace:default}") String namespace) {
		Operator operator = new Operator(config -> config.withKubernetesClient(client)
			.withUseVirtualThreads(true)
			.withLeaderElectionConfiguration(
					LeaderElectionConfigurationBuilder.aLeaderElectionConfiguration("restorejury-operator")
						.withLeaseNamespace(namespace)
						.build()));
		operator.register(new RestoreTrialReconciler(client), config -> config.settingNamespaces(namespace));
		var postgres = new PostgresRestore(client);
		var mysql = new MysqlRestore(client);
		operator.register(new TrialRunReconciler(run -> switch (run.getSpec().trial().engine()) {
			case PostgreSQL -> postgres;
			case MySQL -> mysql;
		}, Clock.systemUTC(), publisher.enabled() ? publisher : null), config -> config.settingNamespaces(namespace));
		return operator;
	}

	@Bean(destroyMethod = "close")
	HttpEvidencePublisher evidencePublisher(@Value("${restorejury.evidence.endpoint:}") String endpoint,
			@Value("${restorejury.evidence.token:}") String token) {
		return new HttpEvidencePublisher(endpoint, token);
	}

}

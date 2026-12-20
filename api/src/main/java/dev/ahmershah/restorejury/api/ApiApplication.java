package dev.ahmershah.restorejury.api;

import java.util.Arrays;

import dev.ahmershah.restorejury.api.evidence.EvidenceVerifier;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ApiApplication {

	public static void main(String[] args) {
		if (args.length > 0 && "verify".equals(args[0])) {
			int code = verify(Arrays.copyOfRange(args, 1, args.length));
			if (code != 0) {
				System.exit(code);
			}
			return;
		}
		SpringApplication.run(ApiApplication.class, args);
	}

	public static int verify(String... args) {
		try (var context = new SpringApplicationBuilder(ApiApplication.class).web(WebApplicationType.NONE).run(args)) {
			var result = context.getBean(EvidenceVerifier.class).verify();
			System.out.printf("Evidence chain %s (%d records, head %s)%n", result.valid() ? "valid" : "invalid",
					result.entries(), result.headHash());
			return result.valid() ? 0 : 1;
		}
	}

}

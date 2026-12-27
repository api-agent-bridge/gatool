/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.gatool.tests.skeleton;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A body above the 16 MiB Spring AI's transports read by default, on a server whose
 * {@code gatool.mcp.transport.max-request-body-size} allows it. GATool hands its limit to
 * the transport as well, so the property alone decides.
 */
class McpLargeRequestBodyTests {

	private static final int SEVENTEEN_MEBIBYTES = 17 * 1024 * 1024;

	@ParameterizedTest
	@ValueSource(strings = { "STATELESS", "STREAMABLE" })
	void initialize_bodyAboveTheTransportDefaultAndBelowTheProperty_shouldBeAnswered(String protocol) throws Exception {
		String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
				+ "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
				+ "\"clientInfo\":{\"name\":\"large\",\"version\":\"1\"}}}" + " ".repeat(SEVENTEEN_MEBIBYTES);
		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SkeletonApplication.class)
			.web(WebApplicationType.SERVLET)
			.run("--server.port=0", "--spring.ai.mcp.server.protocol=" + protocol,
					"--gatool.mcp.transport.max-request-body-size=20MB",
					"--gatool.mcp.security.unsafe.allow-mcp-calls-without-authentication=true",
					"--gatool.api.url=" + MoviesApiServer.graphQlUrl(),
					"--gatool.api.schema.location=classpath:io/gatool/fixtures/movies/movies.graphqls");
				HttpClient client = HttpClient.newHttpClient()) {
			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
				.header("Content-Type", "application/json")
				.header("Accept", "application/json, text/event-stream")
				.timeout(Duration.ofSeconds(20))
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();

			HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

			assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
			assertThat(response.body()).contains("\"protocolVersion\":\"2025-11-25\"");
		}
	}

	@SpringBootApplication
	static class SkeletonApplication {

	}

}

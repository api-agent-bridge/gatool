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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A request for a method the server does not serve, on the stateful transport: the
 * {@code -32601} arrives as an SSE event, and the server then ends the response stream,
 * which the Streamable HTTP transport asks for. MCP Java SDK 2.0.0 left that stream open.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "spring.ai.mcp.server.protocol=STREAMABLE", "spring.application.name=gatool-skeleton-tests",
				"gatool.mcp.security.unsafe.allow-mcp-calls-without-authentication=true",
				"gatool.api.schema.location=classpath:io/gatool/fixtures/movies/movies.graphqls" })
class McpStatefulUnknownMethodStreamTests {

	private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
			+ "\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
			+ "\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";

	private static final String RESOURCES_LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"resources/list\","
			+ "\"params\":{}}";

	@LocalServerPort
	private int port;

	@DynamicPropertySource
	static void movieApi(DynamicPropertyRegistry registry) {
		registry.add("gatool.api.url", MoviesApiServer::graphQlUrl);
	}

	@Test
	void resourcesList_onAServerWithoutTheResourcesCapability_shouldSendMethodNotFoundAndEndTheStream()
			throws Exception {
		HttpClient client = HttpClient.newHttpClient();
		try {
			HttpResponse<String> opened = client.send(request(INITIALIZE, null), HttpResponse.BodyHandlers.ofString());
			String session = opened.headers().firstValue("Mcp-Session-Id").orElseThrow();

			HttpResponse<InputStream> response = client.send(request(RESOURCES_LIST, session),
					HttpResponse.BodyHandlers.ofInputStream());

			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
			BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
			String event = CompletableFuture.supplyAsync(() -> readUntilTheError(reader)).get(10, TimeUnit.SECONDS);
			assertThat(event).contains("\"id\":2").contains("-32601");

			// The read waits at most ten seconds, so a stream left open fails the test.
			CompletableFuture<Integer> nextByte = CompletableFuture.supplyAsync(() -> {
				try {
					return reader.read();
				}
				catch (IOException ex) {
					return -2;
				}
			});
			assertThat(nextByte.get(10, TimeUnit.SECONDS)).as("the end of the stream").isEqualTo(-1);
		}
		finally {
			client.shutdownNow();
		}
	}

	// Reads SSE lines until the data line carrying the JSON-RPC error arrives, and then
	// the empty line that ends that event, so the next read waits for what the server
	// sends after the event.
	private static String readUntilTheError(BufferedReader reader) {
		try {
			String line;
			String event = null;
			while ((line = reader.readLine()) != null) {
				if (line.startsWith("data:") && line.contains("\"error\"")) {
					event = line;
				}
				else if (event != null && line.isEmpty()) {
					return event;
				}
			}
			return "the stream ended without the error event";
		}
		catch (IOException ex) {
			return "the stream failed: " + ex;
		}
	}

	private HttpRequest request(String body, String sessionId) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + "/mcp"))
			.timeout(Duration.ofSeconds(20))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("MCP-Protocol-Version", "2025-11-25")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (sessionId != null) {
			request.header("Mcp-Session-Id", sessionId);
		}
		return request.build();
	}

	@SpringBootApplication
	static class SkeletonApplication {

	}

}

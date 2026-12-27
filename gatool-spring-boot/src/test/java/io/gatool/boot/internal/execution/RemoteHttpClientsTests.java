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

package io.gatool.boot.internal.execution;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * What GATool's clients do with the request factory builder of the application.
 */
class RemoteHttpClientsTests {

	@Test
	void apiClientBuilder_builderThatSetsPropertiesThroughReflection_shouldStopNamingTheBuilderAndTheWaysOut() {
		// Spring Boot's reflective builder sets the deadlines of a factory class it does
		// not know and refuses the redirect rule. Boot's sentence alone, "Unable to set
		// redirect follow using reflection", does not name the builder or what to declare
		// in its place.
		RemoteHttpClients clients = new RemoteHttpClients(RestClient.builder(), HttpClientSettings.defaults(),
				ClientHttpRequestFactoryBuilder.of(FactoryOfTheApplication::new));

		assertThatIllegalStateException().isThrownBy(() -> clients.apiClientBuilder(DataSize.ofMegabytes(1)))
			.withMessageStartingWith("GATool asks the application's ClientHttpRequestFactoryBuilder for a request "
					+ "factory that leaves redirects unfollowed, and the builder ")
			.withMessageContaining("refused: Unable to set redirect follow using reflection.")
			.withMessageContaining("ClientHttpRequestFactoryBuilder.of(...)")
			.withMessageContaining("ClientHttpRequestFactoryBuilder.jdk()")
			.withMessageEndingWith(
					"applies the timeouts of the settings it receives and leaves redirects " + "unfollowed.")
			.withCauseInstanceOf(IllegalStateException.class);
	}

	@Test
	void schemaClient_builderThatSetsPropertiesThroughReflection_shouldStopWithTheSameSentence() {
		RemoteHttpClients clients = new RemoteHttpClients(RestClient.builder(), HttpClientSettings.defaults(),
				ClientHttpRequestFactoryBuilder.of(FactoryOfTheApplication::new));

		assertThatIllegalStateException().isThrownBy(() -> clients.schemaClient(DataSize.ofMegabytes(1)))
			.withMessageStartingWith("GATool asks the application's ClientHttpRequestFactoryBuilder for a request "
					+ "factory that leaves redirects unfollowed");
	}

	@Test
	void tokenEndpointClientBuilder_builderThatSetsPropertiesThroughReflection_shouldStopWithTheSameSentence() {
		RemoteHttpClients clients = new RemoteHttpClients(RestClient.builder(), HttpClientSettings.defaults(),
				ClientHttpRequestFactoryBuilder.of(FactoryOfTheApplication::new));

		assertThatIllegalStateException().isThrownBy(clients::tokenEndpointClientBuilder)
			.withMessageStartingWith("GATool asks the application's ClientHttpRequestFactoryBuilder for a request "
					+ "factory that leaves redirects unfollowed");
	}

	@ParameterizedTest
	@EnumSource(names = { "FOLLOW_WHEN_POSSIBLE", "FOLLOW" })
	void tokenEndpointClientBuilder_issuerAnsweringARedirect_shouldKeepTheClientSecretFromTheOtherHost(
			HttpRedirects ofTheApplication) throws IOException {
		// The JDK client posts the whole form again on a 307, and the form carries the
		// client secret under client_secret_post.
		List<String> receivedByTheOtherHost = new CopyOnWriteArrayList<>();
		HttpServer otherHost = serve((exchange) -> {
			receivedByTheOtherHost.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			exchange.sendResponseHeaders(200, -1);
		});
		HttpServer issuer = serve((exchange) -> {
			exchange.getResponseHeaders().add("Location", urlOf(otherHost));
			exchange.sendResponseHeaders(307, -1);
		});
		RemoteHttpClients clients = new RemoteHttpClients(RestClient.builder(),
				HttpClientSettings.defaults().withRedirects(ofTheApplication), ClientHttpRequestFactoryBuilder.jdk());
		RestClient.Builder builder = clients.tokenEndpointClientBuilder();
		assertThat(builder).isNotNull();

		try {
			HttpStatusCode status = builder.build()
				.post()
				.uri(urlOf(issuer))
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body("grant_type=client_credentials&client_secret=s3cret")
				.exchange((request, response) -> response.getStatusCode());

			assertThat(status.value()).isEqualTo(307);
			assertThat(receivedByTheOtherHost).isEmpty();
		}
		finally {
			issuer.stop(0);
			otherHost.stop(0);
		}
	}

	private static HttpServer serve(HttpHandler handler) throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/token", (exchange) -> {
			try (exchange) {
				handler.handle(exchange);
			}
		});
		server.start();
		return server;
	}

	private static String urlOf(HttpServer server) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
	}

	@Test
	void apiClientBuilder_builderWrittenAsALambda_shouldBuildTheClient() {
		ClientHttpRequestFactoryBuilder<ClientHttpRequestFactory> ofTheApplication = (
				settings) -> new FactoryOfTheApplication();
		RemoteHttpClients clients = new RemoteHttpClients(RestClient.builder(), HttpClientSettings.defaults(),
				ofTheApplication);

		assertThat(clients.apiClientBuilder(DataSize.ofMegabytes(1))).isNotNull();
	}

}

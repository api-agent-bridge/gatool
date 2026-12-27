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

package io.gatool.boot.mcp.internal.transport;

import java.util.Set;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads the members of a JSON-RPC message that {@link McpComplianceFilter} checks, and
 * leaves the rest of the body out of memory.
 *
 * <p>
 * The filter reads a body before any token is checked, so what a body costs there is what
 * an anonymous caller can make this server spend. A tree of every value takes about 31
 * times the bytes of a body made of empty objects. The parser here still reads the whole
 * body, so broken JSON is found wherever it is, and it keeps the few members the rules
 * look at.
 *
 * @author Željko Kozina
 */
final class JsonRpcOutline {

	private static final String PARAMS = "params";

	private static final Set<String> MESSAGE_MEMBERS = Set.of("jsonrpc", "id", "method", PARAMS);

	private static final Set<String> PARAMS_MEMBERS = Set.of("name", "arguments");

	private JsonRpcOutline() {
	}

	/**
	 * Returns the outline of a body: the message with the members {@code jsonrpc},
	 * {@code id}, {@code method} and {@code params} alone, and {@code params} with
	 * {@code name} and {@code arguments} alone. A string, a number, a boolean and a null
	 * keep their value. Any other object or array in the outline is empty, because the
	 * rules read its type.
	 *
	 * <p>
	 * A member written twice counts with its last value, which is how the MCP SDK reads
	 * the message as well.
	 * @param body the text of the body
	 * @param jsonMapper the mapper whose reading features apply
	 * @return the outline, and a missing node for a body without a JSON value
	 * @throws JacksonException when the body is not valid JSON
	 */
	static JsonNode read(String body, JsonMapper jsonMapper) {
		try (JsonParser parser = jsonMapper.createParser(body)) {
			JsonToken first = parser.nextToken();
			if (first == null) {
				return JsonNodeFactory.instance.missingNode();
			}
			JsonNode outline = (first == JsonToken.START_OBJECT) ? readObject(parser, MESSAGE_MEMBERS)
					: readValue(parser, first);
			if (jsonMapper.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS) && parser.nextToken() != null) {
				throw new StreamReadException(parser, "The body holds more than one JSON value.");
			}
			return outline;
		}
	}

	// Reads the object the parser stands on up to its closing brace, and keeps the named
	// members.
	private static ObjectNode readObject(JsonParser parser, Set<String> kept) {
		ObjectNode object = JsonNodeFactory.instance.objectNode();
		while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
			String name = parser.currentName();
			JsonToken value = parser.nextToken();
			if (!kept.contains(name)) {
				parser.skipChildren();
			}
			else if (PARAMS.equals(name) && value == JsonToken.START_OBJECT) {
				object.set(name, readObject(parser, PARAMS_MEMBERS));
			}
			else {
				object.set(name, readValue(parser, value));
			}
		}
		return object;
	}

	private static JsonNode readValue(JsonParser parser, @Nullable JsonToken token) {
		JsonNodeFactory nodes = JsonNodeFactory.instance;
		return switch (token) {
			case START_OBJECT -> {
				parser.skipChildren();
				yield nodes.objectNode();
			}
			case START_ARRAY -> {
				parser.skipChildren();
				yield nodes.arrayNode();
			}
			case VALUE_STRING -> nodes.stringNode(parser.getString());
			case VALUE_NUMBER_INT -> switch (parser.getNumberType()) {
				case INT -> nodes.numberNode(parser.getIntValue());
				case LONG -> nodes.numberNode(parser.getLongValue());
				default -> nodes.numberNode(parser.getBigIntegerValue());
			};
			case VALUE_NUMBER_FLOAT -> nodes.numberNode(parser.getDoubleValue());
			case VALUE_TRUE -> nodes.booleanNode(true);
			case VALUE_FALSE -> nodes.booleanNode(false);
			case null, default -> nodes.nullNode();
		};
	}

}

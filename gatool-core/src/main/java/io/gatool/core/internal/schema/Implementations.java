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

package io.gatool.core.internal.schema;

import java.util.List;
import java.util.Objects;

import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;

/**
 * Reads the object types that implement an interface.
 *
 * <p>
 * graphql-java 26 declares {@link GraphQLSchema#getImplementations} nullable, and its
 * code answers an interface without implementations with an empty list. This class gives
 * every caller that empty list.
 *
 * @author Željko Kozina
 */
public final class Implementations {

	private Implementations() {
	}

	/**
	 * Returns the object types that implement an interface.
	 * @param schema the schema the interface belongs to
	 * @param interfaceType the interface
	 * @return the object types, empty where the schema does not have one for the
	 * interface
	 */
	public static List<GraphQLObjectType> of(GraphQLSchema schema, GraphQLInterfaceType interfaceType) {
		return Objects.requireNonNullElse(schema.getImplementations(interfaceType), List.of());
	}

}

/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.commons.xml.secure;

import javax.xml.validation.Schema;

/**
 * Allows a schema to supply a compatible representation to a secured DOM or SAX parser factory.
 *
 * <p>
 * Keeping this contract separate from the validator implementations lets applications shade either parser factory without pulling in the validation stack.
 * </p>
 */
abstract class ParserSchema extends Schema {

    /**
     * Selects the schema to install on the underlying parser factory. Caller-provided schemas and {@code null} pass through unchanged.
     *
     * @param schema the schema supplied to {@code setSchema}.
     * @param factory the class of the underlying DOM or SAX factory.
     * @return the schema for the parser, or {@code null} when clearing the schema.
     */
    static Schema forParser(final Schema schema, final Class<?> factory) {
        return schema instanceof ParserSchema ? ((ParserSchema) schema).forParser(factory) : schema;
    }

    /**
     * Gets the schema to install on the given factory.
     *
     * @param factory the class of the underlying DOM or SAX factory.
     * @return the compatible schema, or this wrapper when the factory needs its secured validator handler.
     */
    abstract Schema forParser(Class<?> factory);
}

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

import java.util.Objects;

import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import javax.xml.validation.ValidatorHandler;

import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;

/**
 * {@link Schema} wrapper that secures every {@link Validator} and {@link ValidatorHandler} the inner Schema produces: each {@link Validator} is wrapped in
 * {@link SecureValidator} (which rewrites the Source through {@link SecureSAXParserFactory#secure(javax.xml.transform.Source, boolean)} and installs the
 * resolver floor), and each {@link ValidatorHandler} is wrapped in a {@link SecureValidatorHandler} that keeps the same ignore-all resolver floor so
 * {@code xsi:schemaLocation} is not resolved during SAX-driven validation.
 */
final class SecureSchema extends ParserSchema {

    private static final String JDK_XERCES = "com.sun.org.apache.xerces.internal.jaxp.";
    private static final String APACHE_XERCES = "org.apache.xerces.jaxp.";
    private static final String USE_GRAMMAR_POOL_ONLY = "http://apache.org/xml/features/internal/validation/schema/use-grammar-pool-only";

    /**
     * Identifies a compiled Xerces schema whose grammars are fixed. A schema created without sources or configured to load additional grammars
     * needs the resolver on {@link SecureValidatorHandler} for instance-supplied schema locations.
     *
     * @param schema the compiled schema.
     * @param factory the factory that compiled the schema, or {@code null} for a schema created without sources.
     * @return the matching parser factory package prefix, or {@code null} to keep the wrapper.
     */
    private static String getParserPackage(final Schema schema, final SchemaFactory factory) {
        if (factory == null) {
            return null;
        }
        final String name = factory.getClass().getName();
        final String prefix;
        if ((JDK_XERCES + "validation.XMLSchemaFactory").equals(name)) {
            prefix = JDK_XERCES;
        } else if ((APACHE_XERCES + "validation.XMLSchemaFactory").equals(name)) {
            prefix = APACHE_XERCES;
        } else {
            return null;
        }
        try {
            return factory.getFeature(USE_GRAMMAR_POOL_ONLY) ? prefix : null;
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            // Some OpenJDK 8 builds expose this feature only on the compiled schema's validator.
        }
        try {
            return schema.newValidator().getFeature(USE_GRAMMAR_POOL_ONLY) ? prefix : null;
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            return null;
        }
    }

    private final Schema delegate;

    /** Xerces package of compatible parser factories, or {@code null} to retain this wrapper. */
    private final String parserPackage;

    /**
     * Snapshot of the factory's {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} outcome, carried onto every produced Validator.
     */
    final boolean overrideDefaultParser;

    /**
     * Captures the parser compatibility of a schema at compilation time.
     *
     * @param delegate the compiled schema.
     * @param overrideDefaultParser whether validators should use the pluggable parser lookup.
     * @param factory the compiling factory, or {@code null} for a schema created without sources.
     * @throws NullPointerException if {@code delegate} is {@code null}.
     */
    SecureSchema(final Schema delegate, final boolean overrideDefaultParser, final SchemaFactory factory) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.parserPackage = getParserPackage(delegate, factory);
        this.overrideDefaultParser = overrideDefaultParser;
    }

    /**
     * Gets the schema for a DOM or SAX factory.
     *
     * <p>
     * Xerces recognizes its own grammar pool through its internal {@code XSGrammarPoolContainer} interface. Passing the wrapper selects its generic
     * validator adapter, which loses DOM ID and type information, normalized attribute values and DTD declarations needed for {@code xs:ENTITY}.
     * The provider and class loader must match for the parser to recognize that interface. The secured parser still handles entity resolution, and
     * the public schema stays wrapped.
     * </p>
     */
    @Override
    Schema forParser(final Class<?> factory) {
        if (parserPackage != null && delegate.getClass().getClassLoader() == factory.getClassLoader()) {
            final String name = factory.getName();
            if (name.equals(parserPackage + "DocumentBuilderFactoryImpl") || name.equals(parserPackage + "SAXParserFactoryImpl")) {
                return delegate;
            }
        }
        return this;
    }

    @Override
    public Validator newValidator() {
        return new SecureValidator(delegate.newValidator(), overrideDefaultParser);
    }

    @Override
    public ValidatorHandler newValidatorHandler() {
        return new SecureValidatorHandler(delegate.newValidatorHandler());
    }
}

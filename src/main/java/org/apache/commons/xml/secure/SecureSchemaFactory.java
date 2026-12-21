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

import java.lang.invoke.MethodHandle;
import java.util.Objects;

import javax.xml.XMLConstants;
import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.transform.Source;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.SchemaFactoryConfigurationError;
import javax.xml.validation.Validator;

import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;

/**
 * Creates new, secure {@link SchemaFactory} instances.
 * <p>
 * Beyond the three universal guarantees on {@link org.apache.commons.xml.secure}:
 * </p>
 * <ul>
 * <li>{@code xs:import}, {@code xs:include} and {@code xs:redefine} schemaLocation URIs are not resolved during schema compilation,</li>
 * <li>{@code xsi:schemaLocation} / {@code xsi:noNamespaceSchemaLocation} hints in instance documents are not resolved during validation, and</li>
 * <li>the content model a schema expands into is bounded, on every implementation offering a limit for it. A loader expands a repeated particle while building
 * the DFA, so a compact schema carrying a large {@code maxOccurs} would otherwise exhaust memory or CPU (see Xerces'
 * <a href="https://xerces.apache.org/xerces2-j/properties.html#security-manager">security manager</a>, which caps that expansion at 3,000 nodes).</li>
 * </ul>
 * <p>
 * The same guarantees apply to {@link javax.xml.validation.Validator} and {@link javax.xml.validation.ValidatorHandler} instances produced from the resulting
 * {@link javax.xml.validation.Schema}.
 * </p>
 *
 * <p>
 * On Java 14 and later, the handler returned by {@link Schema#newValidatorHandler()} forwards each {@code ContentHandler.declaration} callback
 * it receives to the provider's validator handler, preserving the XML version, encoding and standalone values.
 * </p>
 *
 * <p>
 * Use {@link SchemaFactory#setResourceResolver(LSResourceResolver)} to supply approved resources during compilation. When the library creates
 * a reader for a {@link javax.xml.transform.stream.StreamSource} or a {@link javax.xml.transform.sax.SAXSource} without a reader, the resolver
 * also receives requests for the schema document's DTD and external entities with type {@link XMLConstants#XML_DTD_NS_URI}. A caller-supplied
 * reader retains its own entity resolver. Configure validation-time resolution separately on the validator or validator handler.
 * </p>
 * <p>
 * When a {@link Validator} supports {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER}, its current setting controls provider lookup for
 * readers the library creates during validation and for the serializer used with a {@link javax.xml.transform.stream.StreamResult}.
 * If the validator cannot report the feature, the library uses the setting captured when the schema was created.
 * </p>
 * <p>
 * When a secure DOM or SAX factory and a compiled schema use the same JDK or Apache Xerces implementation, the parser can use the schema's fixed
 * grammar pool directly. This preserves DOM ID and type information, normalized attribute values and validation of unparsed entity names. Calling
 * {@code getSchema()} on the factory or parser still returns the secure schema. Schemas that can load further grammars during parsing and schemas
 * from other providers use the secured {@link javax.xml.validation.ValidatorHandler} path.
 * </p>
 * <p>
 * This class is not itself a {@link SchemaFactory}, so it inherits none of the static JAXP factory methods. A caller therefore cannot obtain an unsecured
 * factory through this class by calling a method such as {@code newDefaultInstance()}. The secure factories are instances of a nested, non-public wrapper
 * class.
 * </p>
 *
 * <h2>Validation Output</h2>
 * <p>
 * When validating a {@link javax.xml.transform.stream.StreamSource} into a {@link javax.xml.transform.stream.StreamResult}, supply a writer, an output
 * stream or a file URI. For other destinations, open the stream yourself. The validator leaves caller-supplied writers and output streams open, even if
 * validation fails. The parser may close the input reader or stream. When both system IDs identify files and no streams are supplied, the validator
 * rejects attempts to write to the input file. For a {@code file:} input URL, this check ignores the query and fragment and resolves relative paths
 * against the working directory. The XML reader must still be able to open the original URL. Validation streams the augmented XML, so a failure
 * can leave partial output.
 * </p>
 * <p>
 * If you supply an {@link java.io.OutputStreamWriter} directly, the validator checks its encoding before writing element and attribute names,
 * namespace prefixes and processing instructions. If the encoding cannot represent them, the validator throws {@link SAXException} even when
 * the underlying serializer would let the writer silently replace characters. The serializer can use character references in text and attribute
 * values. Other writers may hide their encoding from the validator.
 * </p>
 * <p>
 * For XML 1.1, the validator writes restricted characters, NEL (U+0085) and LINE SEPARATOR (U+2028) as character references. This preserves both
 * explicit and schema-defaulted attribute values when the output is parsed again. A literal restricted character would make the XML malformed,
 * and a literal NEL or LINE SEPARATOR in an attribute would become a space. See <em>Validation Output</em> in the Javadoc overview for examples.
 * </p>
 * <p>
 * An internal entity can introduce a carriage return into processing instruction data. On reparsing, XML 1.0 and 1.1 normalize a literal
 * carriage return or CRLF pair to a single line feed. A character reference cannot preserve the carriage return either, because
 * {@code <?test one&#xD;two?>} contains the literal text {@code one&#xD;two}.
 * </p>
 * <p>
 * When {@link Validator#validate(Source, javax.xml.transform.Result) Validator.validate(Source, Result)} writes a {@code StreamSource} to a
 * {@code StreamResult}, the validator throws {@link SAXException} if the parser reports a carriage return in processing instruction data.
 * JAXP does not explicitly require this data-integrity check. For XML 1.1 the validator also rejects NEL, LINE SEPARATOR and restricted characters
 * in that data. These checks apply even to schema-valid documents. Validation without output skips them.
 * </p>
 * <p>
 * If a schema supplies a default {@code xs:QName} value such as {@code p:yes}, declare {@code p} in the input document as well. The validator's SAX
 * events can contain the default value without the namespace binding from the schema. On Android with Xalan, use a byte stream or a UTF-8 or UTF-16
 * writer. Other writer encodings require a JDK serializer.
 * </p>
 *
 * @see org.apache.commons.xml.secure
 */
public final class SecureSchemaFactory {

    /**
     * Capability-driven secure wrapper for any {@link SchemaFactory} on the classpath, the same recipe for every implementation. It is the entry point reached
     * by {@link SecureSchemaFactory#newInstance(String)}. The factory uses the provider's own limits with {@code FEATURE_SECURE_PROCESSING} enabled.
     *
     * <p>
     * Three layers cooperate:
     * </p>
     * <ol>
     *   <li>{@link SecureSchemaFactory} installs an ignore-all {@link FallbackIgnoreLSResourceResolver} floor on the factory (blocking
     *       {@code xs:import}/{@code xs:include}/{@code xs:redefine} at compile time) and rewrites the Source on every {@code newSchema(Source[])} entry point
     *       through {@link SecureSAXParserFactory#secure(Source, boolean, EntityResolver)}.</li>
     *   <li>{@link SecureSchema} wraps every Validator/ValidatorHandler the inner Schema produces and re-installs the floor on each (blocking
     *       {@code xsi:schemaLocation} at validation time), since neither the JDK nor Xerces reliably propagates it through {@code Schema}.</li>
     *   <li>{@link SecureValidator} supplies a secure reader for stream sources and SAX inputs without a reader during validation.</li>
     * </ol>
     *
     * <p>
     * The secure reader supplied by {@link SecureSAXParserFactory#secure(Source, boolean, EntityResolver)} enforces processing limits on the schema
     * document, including its DTD and entities. One limit it cannot
     * supply is content-model expansion: a large {@code maxOccurs} is expanded by the schema loader when it builds the DFA, after parsing and without the
     * reader, so {@code FEATURE_SECURE_PROCESSING} is set on the factory as well, which is what installs that bound on external Xerces (the stock JDK applies
     * it unconditionally). The JAXP 1.5 {@code ACCESS_EXTERNAL_*} properties are still not set explicitly: the resolver floor already blocks the same fetches
     * on
     * every implementation, and the JDK 8 {@code SchemaFactory} has a bug whereby those properties keep blocking even when a caller's own resolver would grant
     * access. The floor is a non-removable lower bound: a caller-set {@link LSResourceResolver} is routed through it (opting a specific lookup in by returning
     * a non-{@code null} result) rather than replacing it, so the securing (or the floor) cannot be dropped by swapping the resolver.
     * </p>
     */
    private static final class Wrapper extends SchemaFactory {

        private final SchemaFactory delegate;


        private final FallbackIgnoreLSResourceResolver floor = new FallbackIgnoreLSResourceResolver(null);

        /**
         * Constructs a new instance.
         *
         * @param delegate The delegate to wrap; must not be {@code null}.
         * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
         */
        private Wrapper(final SchemaFactory delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            // Content-model expansion happens in the schema loader, after parsing, so the injected reader's limits cannot reach it.
            SecureSchemaFactory.setFeature(delegate, XMLConstants.FEATURE_SECURE_PROCESSING, true);
            // Compile-time block for xs:import/include/redefine; the wrappers carry the rest (per-product resolver, source rewriting, limits via the reader).
            delegate.setResourceResolver(floor);
        }

        @Override
        public ErrorHandler getErrorHandler() {
            return delegate.getErrorHandler();
        }

        @Override
        public boolean getFeature(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
            return delegate.getFeature(name);
        }

        @Override
        public Object getProperty(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
            return delegate.getProperty(name);
        }

        @Override
        public LSResourceResolver getResourceResolver() {
            return floor.getDelegate();
        }

        @Override
        public boolean isSchemaLanguageSupported(final String schemaLanguage) {
            return delegate.isSchemaLanguageSupported(schemaLanguage);
        }

        @Override
        public Schema newSchema() throws SAXException {
            // Dynamic schemas can load schemas during parsing, so keep the secure wrapper in place.
            return new SecureSchema(delegate.newSchema(), overrideDefaultParser(), null);
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public Schema newSchema(final Source[] schemas) throws SAXException {
            return new SecureSchema(delegate.newSchema(secure(schemas)), overrideDefaultParser(), delegate);
        }

        /**
         * Tests whether parsers should be instantiated via {@code newInstance()} instead of {@code newDefaultInstance()}.
         *
         * <p>
         * The JDK implementation of {@link SchemaFactory} uses the JDK parsers while {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} is unset or
         * {@code false}.
         * </p>
         *
         * @return {@code true} if parsers should be created via {@code newInstance()}.
         */
        private boolean overrideDefaultParser() {
            try {
                return delegate.getFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER);
            } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
                return true;
            }
        }

        /**
         * Secures every schema source through {@link SecureSAXParserFactory#secure(Source, boolean, EntityResolver)}.
         * The schema loader resolves imports and includes, but the XML reader encounters the schema's own DTD and external entities
         * before the loader sees the schema declarations. Both need access to the caller's resource resolver.
         *
         * @param schemas The schema sources to secure; must not be {@code null}.
         * @return a new array of secure sources.
         * @throws IllegalStateException     Thrown if the underlying implementation cannot provide a secure reader.
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        private Source[] secure(final Source[] schemas) {
            final Source[] secure = new Source[schemas.length];
            final boolean overrideDefaultParser = overrideDefaultParser();
            final LSResourceResolver resolver = getResourceResolver();
            final EntityResolver entities = resolver == null ? null : new SchemaEntityResolver(resolver);
            for (int i = 0; i < schemas.length; i++) {
                secure[i] = SecureSAXParserFactory.secure(schemas[i], overrideDefaultParser, entities);
            }
            return secure;
        }

        @Override
        public void setErrorHandler(final ErrorHandler errorHandler) {
            delegate.setErrorHandler(errorHandler);
        }

        @Override
        public void setFeature(final String name, final boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
            delegate.setFeature(name, value);
        }


        @Override
        public void setProperty(final String name, final Object object) throws SAXNotRecognizedException, SAXNotSupportedException {
            delegate.setProperty(name, object);
        }

        @Override
        public void setResourceResolver(final LSResourceResolver resourceResolver) {
            // Route a caller resolver through the floor instead of replacing it, so the ignore-all lower bound cannot be removed.
            floor.setDelegate(resourceResolver);
        }
    }

    /**
     * Class name of the JDK's built-in default implementation, the Java 8 fallback for {@link #newDefaultInstance()}.
     */
    private static final String JDK_SCHEMA_FACTORY = "com.sun.org.apache.xerces.internal.jaxp.validation.XMLSchemaFactory";

    private static final MethodHandle MH_newDefaultInstance = MethodHandleFactory.findStatic(SchemaFactory.class, "newDefaultInstance");

    /**
     * Returns a new, secure {@link SchemaFactory} of the system-default implementation, supporting W3C XML Schema 1.0.
     * <p>
     * Obtained from {@code SchemaFactory.newDefaultInstance()} where the platform provides it (Java 9 or later), by instantiating the JDK's built-in
     * implementation directly on Java 8, and by the standard {@link #newInstance(String)} lookup where the platform provides neither (for example, Android,
     * whose lookup falls back to exactly the Xerces implementation this library recognizes).
     * </p>
     *
     * @return A secure factory.
     * @throws IllegalStateException    Thrown if a required secure setting cannot be applied to the underlying implementation.
     * @throws IllegalArgumentException Thrown from the {@link #newInstance(String)} lookup this method falls back to on a platform that provides neither
     *                                 {@code newDefaultInstance()} nor the JDK's built-in implementation (for example, Android).
     */
    public static SchemaFactory newDefaultInstance() {
        if (MH_newDefaultInstance != null) {
            return secure(MethodHandleFactory.invokeExact(() -> (SchemaFactory) MH_newDefaultInstance.invokeExact(), SchemaFactoryConfigurationError.class));
        }
        try {
            // Java 8: the method does not exist; instantiate the JDK's built-in default by its class name instead.
            // Load it from the system class loader: the context class loader may not see it (for example an OSGi bundle class loader).
            return newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI, JDK_SCHEMA_FACTORY, ClassLoader.getSystemClassLoader());
        } catch (final IllegalArgumentException e) {
            // Neither exists (for example Android): degrade to the regular lookup, whose Android fallback is exactly the Xerces implementation.
            return newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        }
    }

    /**
     * Returns a new, secure {@link SchemaFactory} for the given schema language.
     *
     * @param schemaLanguage The schema language, as accepted by {@link SchemaFactory#newInstance(String)}.
     * @return A secure factory.
     * @throws IllegalArgumentException        Thrown if no implementation of the schema language is available.
     * @throws NullPointerException            Thrown if {@code schemaLanguage} is {@code null}.
     * @throws SchemaFactoryConfigurationError Thrown if a configuration error is encountered.
     */
    public static SchemaFactory newInstance(final String schemaLanguage) {
        return secure(SchemaFactory.newInstance(schemaLanguage));
    }

    /**
     * Returns a new, secure {@link SchemaFactory} of the given implementation class.
     *
     * @param schemaLanguage   The schema language, as accepted by {@link SchemaFactory#newInstance(String)}.
     * @param factoryClassName The fully qualified class name of the {@link SchemaFactory} implementation.
     * @param classLoader      The class loader used to load the factory class; {@code null} means the current thread's context class loader.
     * @return A secure factory.
     * @throws IllegalArgumentException Thrown if {@code factoryClassName} is {@code null}, or if the factory class cannot be loaded or instantiated, or does
     *                                  not support {@code schemaLanguage}.
     * @throws NullPointerException     Thrown if {@code schemaLanguage} is {@code null}.
     */
    public static SchemaFactory newInstance(final String schemaLanguage, final String factoryClassName, final ClassLoader classLoader) {
        return secure(SchemaFactory.newInstance(schemaLanguage, factoryClassName, classLoader));
    }

    /**
     * Secures a {@link SchemaFactory}.
     *
     * <p>
     * Schema compilation and validation use the same resolver floor on every implementation. {@link SecureSAXParserFactory} secures the readers
     * for schema and instance documents separately. The factory carries {@code FEATURE_SECURE_PROCESSING} to bound content-model expansion in the loader.
     * </p>
     *
     * @param factory The factory to secure; never {@code null}.
     * @return a secure factory.
     */
    static SchemaFactory secure(final SchemaFactory factory) {
        return new Wrapper(factory);
    }

    /**
     * Sets a feature on the delegate, failing closed: an implementation that cannot accept it yields no factory rather than an unsecured one.
     *
     * @param factory The factory to configure; never {@code null}.
     * @param feature The feature name.
     * @param value   The value to set.
     * @throws SecureException Thrown if the implementation rejects the feature.
     */
    private static void setFeature(final SchemaFactory factory, final String feature, final boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (final Exception e) {
            throw SecureException.featureFailed(feature, factory, e);
        }
    }

    private SecureSchemaFactory() {
        // static only
    }
}

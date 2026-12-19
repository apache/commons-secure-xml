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

import java.io.IOException;
import java.util.Objects;

import javax.xml.parsers.SAXParser;
import javax.xml.validation.Schema;

import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.Parser;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.XMLReaderAdapter;

/**
 * {@link SAXParser} that exposes a secure {@link XMLReader} and a matching SAX 1 {@link Parser}.
 *
 * <p>
 * Both views are produced from the same secure reader, so a caller reaching the parser through either the SAX 2 ({@link #getXMLReader()}) or the legacy
 * SAX 1 ({@link #getParser()}) path gets the same securing. The SAX 1 view matters because some consumers, such as Xalan's identity transformer, still ask
 * for a {@link Parser}.
 * </p>
 *
 * <p>
 * The secure reader is computed lazily on first access and cached: securing an {@link XMLReader} can install a new wrapper (Android's Expat path), so
 * every parse must run through the same instance. The {@code parse(...)} overloads inherited from {@link SAXParser} dispatch virtually to
 * {@link #getXMLReader()} and {@link #getParser()}, so they too run through the secure views without further overrides.
 * </p>
 */
final class SecureSAXParser extends SAXParser {

    /**
     * Restores one namespace feature if the SAX 1 adapter changed it.
     *
     * <p>
     * With a separate resource for each feature, try-with-resources attempts both restorations and preserves the original parse exception if either fails.
     * </p>
     */
    private static final class NamespaceFeature implements AutoCloseable {
        private final XMLReader reader;
        private final String name;
        private final boolean value;

        /**
         * Saves the feature value in effect immediately before a SAX 1 parse.
         *
         * @param reader The shared secure reader.
         * @param name The SAX feature name.
         * @throws SAXException if the reader cannot report the feature value.
         */
        NamespaceFeature(final XMLReader reader, final String name) throws SAXException {
            this.reader = reader;
            this.name = name;
            value = reader.getFeature(name);
        }

        @Override
        public void close() throws SAXException {
            if (reader.getFeature(name) != value) {
                reader.setFeature(name, value);
            }
        }
    }

    /**
     * Adapts the shared secure reader for the duration of a SAX 1 parse.
     *
     * <p>
     * {@link XMLReaderAdapter} changes both namespace features and installs itself as the content handler. Its other setters write directly to the reader,
     * including when {@link SAXParser#parse(InputSource, org.xml.sax.HandlerBase)} registers a handler. Keep those registrations local until parsing starts,
     * then honor changes immediately as required by {@link Parser}.
     * </p>
     */
    private static final class Sax1Adapter extends XMLReaderAdapter {

        /**
         * Inherit the reader's current handler until the caller explicitly sets one, including {@code null} to clear it.
         */
        private static final DefaultHandler UNSET = new DefaultHandler();

        private final XMLReader reader;
        private DTDHandler dtdHandler = UNSET;
        private EntityResolver entityResolver = UNSET;
        private ErrorHandler errorHandler = UNSET;
        private boolean parsing;

        /**
         * Creates the SAX 1 view of the parser's secure reader.
         *
         * @param reader The shared secure reader.
         */
        Sax1Adapter(final XMLReader reader) {
            super(reader);
            this.reader = reader;
        }

        @Override
        public void parse(final InputSource input) throws IOException, SAXException {
            final ContentHandler content = reader.getContentHandler();
            final DTDHandler dtd = reader.getDTDHandler();
            final EntityResolver resolver = reader.getEntityResolver();
            final ErrorHandler error = reader.getErrorHandler();
            // Restore namespaces before disabling prefixes. A reader can require at least one of the two features to be enabled.
            try (NamespaceFeature prefixes = new NamespaceFeature(reader, "http://xml.org/sax/features/namespace-prefixes");
                    NamespaceFeature namespaces = new NamespaceFeature(reader, "http://xml.org/sax/features/namespaces")) {
                parsing = true;
                if (dtdHandler != UNSET) {
                    reader.setDTDHandler(dtdHandler);
                }
                if (entityResolver != UNSET) {
                    reader.setEntityResolver(entityResolver);
                }
                if (errorHandler != UNSET) {
                    reader.setErrorHandler(errorHandler);
                }
                super.parse(input);
            } finally {
                parsing = false;
                // Leave unchanged handlers alone. On the JDK and Xerces, calling setErrorHandler(null) can silence the reader's default diagnostics.
                if (reader.getContentHandler() != content) {
                    reader.setContentHandler(content);
                }
                if (reader.getDTDHandler() != dtd) {
                    reader.setDTDHandler(dtd);
                }
                if (reader.getEntityResolver() != resolver) {
                    reader.setEntityResolver(resolver);
                }
                if (reader.getErrorHandler() != error) {
                    reader.setErrorHandler(error);
                }
            }
        }

        @Override
        public void parse(final String systemId) throws IOException, SAXException {
            parse(new InputSource(systemId));
        }

        /**
         * Clears the SAX 1 document handler and resumes inheriting the reader's DTD handler, entity resolver and error handler.
         */
        void reset() {
            setDocumentHandler(null);
            dtdHandler = UNSET;
            entityResolver = UNSET;
            errorHandler = UNSET;
        }

        @Override
        public void setDTDHandler(final DTDHandler handler) {
            dtdHandler = handler;
            if (parsing) {
                reader.setDTDHandler(handler);
            }
        }

        @Override
        public void setEntityResolver(final EntityResolver resolver) {
            entityResolver = resolver;
            if (parsing) {
                reader.setEntityResolver(resolver);
            }
        }

        @Override
        public void setErrorHandler(final ErrorHandler handler) {
            errorHandler = handler;
            if (parsing) {
                reader.setErrorHandler(handler);
            }
        }
    }

    /** Schema exposed by the factory when this parser was created, if the delegate holds the native schema. */
    private final Schema attachedSchema;

    private final SAXParser delegate;

    private XMLReader secureXMLReader;
    private Parser secureParser;

    /**
     * Wraps the parser and retains the secure schema independently of later factory changes.
     *
     * @param delegate the parser to wrap.
     * @param attachedSchema the caller's secure schema, or {@code null} to delegate {@link #getSchema()}.
     * @throws NullPointerException if {@code delegate} is {@code null}.
     */
    SecureSAXParser(final SAXParser delegate, final Schema attachedSchema) {
        this.attachedSchema = attachedSchema;
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    @SuppressWarnings("deprecation")
    public Parser getParser() throws SAXException {
        if (secureParser == null) {
            final XMLReader reader = getXMLReader();
            // Reuse the reader directly if it already is a SAX 1 parser; otherwise adapt it, so the SAX 1 path runs through the same secure reader.
            secureParser = reader instanceof Parser ? (Parser) reader : new Sax1Adapter(reader);
        }
        return secureParser;
    }

    @Override
    public Object getProperty(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return delegate.getProperty(name);
    }

    @Override
    public Schema getSchema() {
        return attachedSchema != null ? attachedSchema : delegate.getSchema();
    }

    @Override
    public XMLReader getXMLReader() throws SAXException {
        if (secureXMLReader == null) {
            secureXMLReader = SecureSAXParserFactory.secure(delegate.getXMLReader());
        }
        return secureXMLReader;
    }

    @Override
    public boolean isNamespaceAware() {
        return delegate.isNamespaceAware();
    }

    @Override
    public boolean isValidating() {
        return delegate.isValidating();
    }

    @Override
    public boolean isXIncludeAware() {
        return delegate.isXIncludeAware();
    }

    @Override
    public void reset() {
        delegate.reset();
        // The delegate cannot clear the cached adapter's own handlers. Callers may still hold this same Parser after reset.
        if (secureParser instanceof Sax1Adapter) {
            ((Sax1Adapter) secureParser).reset();
        }
        // The JDK and Xerces reset their existing reader, removing the resolver we installed. Restore it for callers holding either view.
        if (secureXMLReader instanceof SecureXMLReader) {
            ((SecureXMLReader) secureXMLReader).restoreFloor();
        } else {
            secureXMLReader = null;
            secureParser = null;
        }
    }

    @Override
    public void setProperty(final String name, final Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
        delegate.setProperty(name, value);
    }

}

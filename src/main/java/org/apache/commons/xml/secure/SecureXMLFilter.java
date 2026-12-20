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
import java.lang.invoke.MethodHandle;
import java.util.Objects;

import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.SourceLocator;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXSource;

import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLFilter;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.EntityResolver2;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * {@link XMLFilter} that transforms the parsed input through a {@link SecureTransformer} and emits the result as SAX events.
 *
 * <p>
 * Composed from the library's own wrappers instead of delegating to the implementation's filter, because the implementation filters self-provision an
 * unsecured reader for the input (the stock JDK's does so as early as {@code setContentHandler}) and cast a supplied {@link javax.xml.transform.Templates} to
 * their own type, which a wrapped Templates is not. Here the input is parsed by the parent reader, a secure one installed on first {@code parse} when the
 * caller has not set a parent (a caller-set parent is trusted configuration, used as-is), and the transformation runs on a {@link SecureTransformer}, so
 * runtime {@code document()} sits on the resolver floor. The filter is also the transformer's {@link ErrorListener}, forwarding TrAX error reports to the
 * caller-set {@link org.xml.sax.ErrorHandler} the way the parent reader's SAX reports are.
 * </p>
 *
 * <p>
 * The parent sees the filter as its resolver. Implementing {@link EntityResolver2} lets the parent select the extended callbacks when
 * {@code use-entity-resolver2} is enabled. {@link XMLFilterImpl} already forwards the two-argument callback. Unresolved requests return to the
 * parent, where a secure reader applies its fallback.
 * </p>
 *
 * <p>
 * Every parse runs on the one {@link SecureTransformer} the filter is constructed with, the way every stock TrAX filter is built from a single
 * Transformer. The filter is therefore reusable for successive parses and inherits that transformer's reuse contract: one parse at a time, not two threads at
 * once.
 * </p>
 */
final class SecureXMLFilter extends XMLFilterImpl implements EntityResolver2, ErrorListener {

    /**
     * Routes transformed content and lexical events to separate handlers.
     *
     * <p>
     * Apache Xalan and Saxon look for a {@link LexicalHandler} on the result's content handler even when the caller supplies a separate one through
     * {@link SAXResult#setLexicalHandler(LexicalHandler)}. Present both interfaces on one object so these providers also honor the caller's choice.
     * {@link XMLFilterImpl} forwards the content events except the XML declaration.
     * </p>
     */
    static final class ResultHandler extends XMLFilterImpl implements LexicalHandler {

        /**
         * The XML declaration callback added in Java 14, or {@code null} on earlier runtimes.
         */
        private static final MethodHandle MH_declaration =
                MethodHandleFactory.findVirtual(ContentHandler.class, "declaration", void.class, String.class, String.class, String.class);

        private final LexicalHandler lexicalHandler;

        /**
         * Constructs a handler for the transformed output.
         *
         * @param contentHandler The recipient of content events.
         * @param lexicalHandler The recipient of lexical events.
         */
        ResultHandler(final ContentHandler contentHandler, final LexicalHandler lexicalHandler) {
            setContentHandler(contentHandler);
            this.lexicalHandler = lexicalHandler;
        }

        @Override
        public void comment(final char[] ch, final int start, final int length) throws SAXException {
            lexicalHandler.comment(ch, start, length);
        }

        /**
         * Forwards the XML declaration to the content handler. {@link XMLFilterImpl} inherits the empty default implementation of this callback.
         * Compiling against Java 8 requires omitting {@code @Override} and calling the handler through a method handle.
         *
         * @param version The XML version.
         * @param encoding The declared encoding.
         * @param standalone The standalone declaration.
         * @throws SAXException if the content handler rejects the declaration.
         * @since 1.1.2
         */
        public void declaration(final String version, final String encoding, final String standalone) throws SAXException {
            if (MH_declaration != null) {
                try {
                    MH_declaration.invokeExact(getContentHandler(), version, encoding, standalone);
                } catch (final SAXException | RuntimeException | Error e) {
                    throw e;
                } catch (final Throwable e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        @Override
        public void endCDATA() throws SAXException {
            lexicalHandler.endCDATA();
        }

        @Override
        public void endDTD() throws SAXException {
            lexicalHandler.endDTD();
        }

        @Override
        public void endEntity(final String name) throws SAXException {
            lexicalHandler.endEntity(name);
        }

        @Override
        public void startCDATA() throws SAXException {
            lexicalHandler.startCDATA();
        }

        @Override
        public void startDTD(final String name, final String publicId, final String systemId) throws SAXException {
            lexicalHandler.startDTD(name, publicId, systemId);
        }

        @Override
        public void startEntity(final String name) throws SAXException {
            lexicalHandler.startEntity(name);
        }
    }

    /**
     * SAX property for the lexical handler that receives transformed output.
     */
    private static final String LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler";

    /**
     * System ID of the {@link InputSource} substituted for a caller's {@code null} one in {@link #parse(InputSource)}; a URN, so nothing can fetch it.
     */
    static final String NO_INPUT_SYSTEM_ID = "urn:uuid:a47f732e-9111-42db-b648-5e24b7d663f3";

    /**
     * Bridges a TrAX report to the SAX callback shape.
     *
     * @param e The reported exception.
     * @return The original {@link SAXParseException} where one is the cause, otherwise a synthetic one carrying the locator.
     */
    private static SAXParseException toSAXParseException(final TransformerException e) {
        final Throwable cause = e.getCause();
        if (cause instanceof SAXParseException) {
            return (SAXParseException) cause;
        }
        // Embed the cause rather than the TrAX wrapper, so the originating exception stays directly reachable in the reported chain.
        final Exception embedded = cause instanceof Exception ? (Exception) cause : e;
        final SourceLocator locator = e.getLocator();
        return locator == null
                ? new SAXParseException(e.getMessage(), null, null, -1, -1, embedded)
                : new SAXParseException(e.getMessage(), locator.getPublicId(), locator.getSystemId(), locator.getLineNumber(), locator.getColumnNumber(), embedded);
    }

    /**
     * Explicit output handler, independent of the handler the transformer installs on the parent to read the input.
     */
    private LexicalHandler lexicalHandler;

    /**
     * Snapshot of the transformer's {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} outcome, carried onto the self-provisioned parent reader.
     */
    private final boolean overrideDefaultParser;

    private final Transformer transformer;

    /**
     * Constructs a new instance.
     *
     * @param transformer The transformer every parse runs on; must not be {@code null}.
     * @throws NullPointerException Thrown if {@code transformer} is {@code null}.
     */
    SecureXMLFilter(final SecureTransformer transformer) {
        this.transformer = Objects.requireNonNull(transformer, "transformer");
        this.overrideDefaultParser = transformer.overrideDefaultParser;
        // The filter is the listener, so TrAX error reports reach the caller-set ErrorHandler like the parent reader's SAX reports do.
        transformer.setErrorListener(this);
    }

    /**
     * Forwards a recoverable transformation error to the caller-set {@link org.xml.sax.ErrorHandler}, mirroring the SAX contract: the transformation continues
     * unless that handler throws.
     */
    @Override
    public void error(final TransformerException e) throws TransformerException {
        try {
            error(toSAXParseException(e));
        } catch (final SAXException se) {
            throw new TransformerException(se);
        }
    }

    /**
     * Forwards a fatal transformation error to the caller-set {@link org.xml.sax.ErrorHandler}, then fails the parse like a SAX parser does after
     * {@code fatalError}: some implementations' lenient default listeners would otherwise only print and abort the parse silently.
     */
    @Override
    public void fatalError(final TransformerException e) throws TransformerException {
        try {
            fatalError(toSAXParseException(e));
        } catch (final SAXException se) {
            throw new TransformerException(se);
        }
        throw e;
    }

    @Override
    public InputSource getExternalSubset(final String name, final String baseURI) throws SAXException, IOException {
        return FallbackIgnoreEntityResolver2.getExternalSubset(getEntityResolver(), name, baseURI);
    }

    @Override
    public Object getProperty(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return LEXICAL_HANDLER.equals(name) ? lexicalHandler : super.getProperty(name);
    }

    /**
     * Gets the Transformer this filter drives.
     *
     * @return the filter's {@link Transformer}, never {@code null}.
     */
    Transformer getTransformer() {
        return transformer;
    }

    /**
     * Registers the filter for the parent's SAX callbacks. The transformer installs its own content handler on the parent
     * and delivers the transformed events to the filter's content handler through the {@link SAXResult}.
     *
     * @param parent the reader supplying the input.
     */
    private void installParentHandlers(final XMLReader parent) {
        parent.setEntityResolver(this);
        parent.setDTDHandler(this);
        parent.setErrorHandler(this);
    }

    /**
     * Builds the destination from the handlers registered for this parse. Without an explicit lexical handler, a content handler that implements
     * {@link LexicalHandler} receives lexical events as described by {@link SAXResult#setLexicalHandler(LexicalHandler)}.
     *
     * @return The transformation result.
     * @throws SAXException if no content handler is registered.
     */
    private SAXResult newResult() throws SAXException {
        final ContentHandler content = getContentHandler();
        if (content == null) {
            throw new SAXException("No ContentHandler set on the XMLFilter to receive the transformation result");
        }
        final ContentHandler handler = lexicalHandler == null || lexicalHandler == content ? content : new ResultHandler(content, lexicalHandler);
        final SAXResult result = new SAXResult(handler);
        if (handler instanceof LexicalHandler) {
            result.setLexicalHandler((LexicalHandler) handler);
        }
        return result;
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public void parse(final InputSource input) throws SAXException, IOException {
        final SAXResult result = newResult();
        XMLReader parent = getParent();
        if (parent == null) {
            parent = SecureSAXParserFactory.newXMLReader(overrideDefaultParser);
            setParent(parent);
        } else {
            // Another filter sharing this reader may have replaced the callbacks since setParent() or the previous parse.
            installParentHandlers(parent);
        }
        try {
            // A self-driven parent needs no InputSource, so a caller may pass null here; most TrAX implementations dereference the one they get unchecked.
            // See: https://issues.apache.org/jira/browse/XALANJ-2851
            transformer.transform(new SAXSource(parent, input != null ? input : new InputSource(NO_INPUT_SYSTEM_ID)), result);
        } catch (final TransformerException e) {
            // The parent reader's parse errors and the handler's own exceptions arrive wrapped; rethrow the original rather than nesting the hierarchies.
            final Throwable cause = e.getCause();
            if (cause instanceof SAXException) {
                throw (SAXException) cause;
            }
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new SAXException(e);
        }
    }

    @Override
    public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId) throws SAXException, IOException {
        return FallbackIgnoreEntityResolver2.resolveWithDelegate(getEntityResolver(), name, publicId, baseURI, systemId);
    }

    /**
     * Registers the filter's callbacks immediately on a new parent. Passing {@code null} lets the next parse create a secure reader.
     */
    @Override
    public void setParent(final XMLReader parent) {
        super.setParent(parent);
        if (parent != null) {
            installParentHandlers(parent);
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Keep the output lexical handler on the filter. Forwarding it to the parent would register it for input events, where the transformer can replace it.
     * </p>
     */
    @Override
    public void setProperty(final String name, final Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
        if (LEXICAL_HANDLER.equals(name)) {
            if (value != null && !(value instanceof LexicalHandler)) {
                throw new SAXNotSupportedException(LEXICAL_HANDLER + " requires a LexicalHandler or null");
            }
            lexicalHandler = (LexicalHandler) value;
        } else {
            super.setProperty(name, value);
        }
    }

    /**
     * Always throws {@link SAXException} because pushed events would reach the caller's handler untransformed.
     *
     * <p>
     * The stock filters make that role inert too, by dropping the events (Apache Xalan, the JDK) or by not implementing it at all (Saxon).
     * </p>
     *
     * @throws SAXException Thrown on every invocation.
     */
    @Override
    public void startDocument() throws SAXException {
        throw new SAXException("This XMLFilter only implements ContentHandler for technical reasons. To push SAX events, use newTransformerHandler instead.");
    }

    /**
     * Forwards a transformation warning to the caller-set {@link org.xml.sax.ErrorHandler}; the transformation continues unless that handler throws.
     */
    @Override
    public void warning(final TransformerException e) throws TransformerException {
        try {
            warning(toSAXParseException(e));
        } catch (final SAXException se) {
            throw new TransformerException(se);
        }
    }
}

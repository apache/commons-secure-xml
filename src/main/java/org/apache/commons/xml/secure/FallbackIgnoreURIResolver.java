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

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.Source;
import javax.xml.transform.TransformerException;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;

import org.w3c.dom.Document;

/**
 * {@link URIResolver} floor: consults an optional caller-supplied resolver and ignores (resolves to empty) whatever the caller does not resolve.
 * <p>
 * The XSLT counterpart of {@link FallbackIgnoreEntityResolver2}, guarding {@code xsl:import}/{@code xsl:include} at compile time and {@code document()} at
 * transform time. The secure {@link javax.xml.transform.TransformerFactory} and {@link javax.xml.transform.Transformer} wrappers install one of these and
 * route a caller-set resolver through {@link #setDelegate} rather than letting it replace the floor. A caller opts a specific URI in by returning a
 * non-{@code null} {@link Source}; anything left unresolved resolves to an empty {@link Source}, so the external resource is neither fetched nor leaked.
 * </p>
 * <p>
 * The shape of that empty {@link Source} is supplied by the caller: the default is a fresh, well-formed empty DOM document per resolution (which every stock
 * TrAX consumer accepts), while the Saxon path supplies {@code EmptySource.getInstance()} so its consumers get the "empty" shape they expect.
 * </p>
 * <p>
 * An opted-in {@link javax.xml.transform.stream.StreamSource} or reader-less {@link javax.xml.transform.sax.SAXSource} is rewritten to carry a secure reader
 * before it is returned, so the implementation parses the opted-in content on the same floor instead of with an internal reader at its own defaults. A
 * {@link javax.xml.transform.dom.DOMSource} or a {@link javax.xml.transform.sax.SAXSource} carrying the caller's own reader is returned as-is.
 * </p>
 */
final class FallbackIgnoreURIResolver implements URIResolver {

    /**
     * Creates the empty document backing the default ignore outcome.
     * <p>
     * Consumers parse the resolved {@link Source}, and an empty character stream is not a well-formed XML document (XSLTC rejects it for {@code document()} and
     * for an ignored {@code xsl:include}/{@code xsl:import}), so the default supplier answers with a well-formed empty document that evaluates to no content.
     * </p>
     * <p>
     * The document is exposed to the consumer with the resolved {@link Source}, so each resolution gets its own: whatever a consumer does to a document it
     * received cannot surface in another resolution.
     * </p>
     *
     * @param factory The factory to create the document builder with.
     * @return a new empty document.
     * @throws IllegalStateException Thrown if the factory cannot supply a {@link javax.xml.parsers.DocumentBuilder} satisfying its configuration.
     */
    private static Document newEmptyDocument(final DocumentBuilderFactory factory) {
        try {
            return factory.newDocumentBuilder().newDocument();
        } catch (final ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Creates a fresh document with no document element for an empty transformation input or an unresolved URI.
     *
     * @param overrideDefaultParser whether to use the configured parser provider instead of the platform default.
     * @return an empty document source.
     */
    static DOMSource newEmptyDOMSource(final boolean overrideDefaultParser) {
        return new DOMSource(newEmptyDocument(SecureDocumentBuilderFactory.newNSInstance(overrideDefaultParser)));
    }

    private URIResolver delegate;

    /**
     * Resolver for the stylesheet currently being compiled on this thread, or {@code null} for resolvers installed outside a factory.
     */
    private final ThreadLocal<FallbackIgnoreURIResolver> compilation;

    /**
     * Produces the empty {@link Source} returned for an unresolved reference.
     */
    private final Supplier<Source> emptySource;

    /**
     * Whether the opted-in rewrite should use the pluggable parser lookup instead of the platform's built-in parser; read per resolution so the factory-level
     * floor tracks a later
     * {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} toggle.
     */
    private final BooleanSupplier overrideDefaultParser;

    /**
     * Records sources returned to the current associated stylesheet scan, or {@code null} outside a scan.
     */
    private Consumer<Source> associatedSourceRecorder;

    /**
     * Constructs a new resolver.
     *
     * @param delegate         The resolver to delegate resolution to; may be {@code null}.
     * @param emptySource      The empty-{@link Source} supplier for the ignore outcome, or {@code null} for the default empty DOM document.
     * @param overrideDefaultParser whether the opted-in rewrite should use the pluggable parser lookup instead of the platform's built-in parser, read at each
     * resolution.
     */
    FallbackIgnoreURIResolver(final URIResolver delegate, final Supplier<Source> emptySource, final BooleanSupplier overrideDefaultParser) {
        this(delegate, emptySource, overrideDefaultParser, null);
    }

    /**
     * Constructs the resolver installed on a factory shared by multiple stylesheet handlers.
     *
     * @param delegate The initial resolver, or {@code null}.
     * @param emptySource The supplier of empty sources, or {@code null} for an empty DOM.
     * @param overrideDefaultParser Whether to use the configured parser provider.
     * @param compilation The active compilation resolver for this factory, or {@code null} outside a factory.
     */
    FallbackIgnoreURIResolver(final URIResolver delegate, final Supplier<Source> emptySource, final BooleanSupplier overrideDefaultParser,
            final ThreadLocal<FallbackIgnoreURIResolver> compilation) {
        this.compilation = compilation;
        this.delegate = delegate;
        this.emptySource = emptySource != null ? emptySource : () -> newEmptyDOMSource(overrideDefaultParser.getAsBoolean());
        this.overrideDefaultParser = overrideDefaultParser;
    }

    /**
     * Gets the delegate provided by the constructor or set by {@link #setDelegate}, or {@code null}.
     *
     * @return The delegate provided by the constructor or set by {@link #setDelegate}, or {@code null}.
     */
    URIResolver getDelegate() {
        return delegate;
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public Source resolve(final String href, final String base) throws TransformerException {
        final FallbackIgnoreURIResolver snapshot = compilation == null ? null : compilation.get();
        if (snapshot != null) {
            // The caller's resolver can start a separate compilation or associated-stylesheet scan on the same factory.
            compilation.remove();
            try {
                return snapshot.resolveSource(href, base);
            } finally {
                compilation.set(snapshot);
            }
        }
        if (associatedSourceRecorder == null) {
            return resolveSource(href, base);
        }
        // Keep includes and imports from any stylesheet compiled inside the caller's resolver out of the scan.
        final Consumer<Source> recorder = setAssociatedSourceRecorder(null);
        try {
            final Source source = resolveSource(href, base);
            recorder.accept(source);
            return source;
        } finally {
            setAssociatedSourceRecorder(recorder);
        }
    }

    /**
     * Resolves a reference through the caller's resolver and applies the security settings to the result.
     *
     * @param href The URI reference.
     * @param base The base URI.
     * @return The secured source or an empty source for a declined reference.
     * @throws TransformerException If resolution fails or unresolved references are forbidden.
     */
    private Source resolveSource(final String href, final String base) throws TransformerException {
        final Source resolved = delegate != null ? delegate.resolve(href, base) : null;
        if (resolved != null) {
            // The implementation parses the opted-in handle with an internal reader at its own defaults; the rewrite hands it a secure reader instead.
            return SecureSAXParserFactory.secure(resolved, overrideDefaultParser.getAsBoolean());
        }
        if (SecureException.throwOnUnresolved()) {
            throw new TransformerException(SecureException.forbidden("uri", null, null, href, base));
        }
        return emptySource.get();
    }

    /**
     * Sets the destination for sources returned during an associated stylesheet scan.
     *
     * @param recorder The callback for this scan, or {@code null} to suspend recording.
     * @return The previous callback to restore when the scan finishes.
     */
    Consumer<Source> setAssociatedSourceRecorder(final Consumer<Source> recorder) {
        final Consumer<Source> previous = associatedSourceRecorder;
        associatedSourceRecorder = recorder;
        return previous;
    }

    /**
     * Sets the delegate to consult first, replacing any previous delegate. A {@code null} value removes the delegate and leaves a pure ignore-all floor.
     *
     * @param delegate The delegate to consult first, or {@code null} for a pure ignore-all floor.
     */
    void setDelegate(final URIResolver delegate) {
        this.delegate = delegate;
    }
}

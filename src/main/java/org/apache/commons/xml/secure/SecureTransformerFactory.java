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
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.TransformerFactoryConfigurationError;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TemplatesHandler;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamSource;

import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLFilter;
import org.xml.sax.XMLReader;

/**
 * Creates new, secure {@link TransformerFactory} instances.
 * <p>
 * Beyond the three universal guarantees on {@link org.apache.commons.xml.secure}: {@code xsl:import}, {@code xsl:include} and {@code document()} URIs are not
 * resolved.
 * </p>
 * <p>
 * The guarantees govern what the transform reads, not what it writes: an output instruction like {@code xsl:result-document} still writes wherever the
 * stylesheet directs, so an untrusted stylesheet's output destinations must be restricted outside the library.
 * </p>
 * <p>
 * The guarantees apply to every parser the factory creates internally for the standard {@link TransformerFactory} entry points: stylesheet compilation
 * ({@link TransformerFactory#newTemplates(javax.xml.transform.Source) newTemplates(Source)},
 * {@link TransformerFactory#newTransformer(javax.xml.transform.Source) newTransformer(Source)}) and source-document reading at
 * {@code Transformer.transform(Source, Result)} time.
 * </p>
 * <p>
 * At transformation time, a {@link StreamSource} with no byte stream, reader, system ID or public ID represents an empty document.
 * A stylesheet can still produce output from a template matching {@code /}. The transformer passes supplied streams and readers to the secure
 * parser without probing their contents for emptiness.
 * </p>
 * <p>
 * The {@code href} an {@code xml-stylesheet} processing instruction names is content of the document being scanned, so
 * {@link TransformerFactory#getAssociatedStylesheet(Source, String, String, String) getAssociatedStylesheet} treats it as any other content-named reference:
 * install a {@link URIResolver} resolving that href to compile the stylesheet it points at. Without one, the returned {@link Source} carries empty content
 * rather than naming the URI, so compiling it cannot fetch a stylesheet the parsed document chose.
 * </p>
 * <p>
 * A resolved stylesheet's system ID supplies the base URI for relative references. When several processing instructions match, Saxon combines the
 * stylesheets using {@code xsl:import}. Give each resolved source a system ID and handle those import URIs in the resolver at compilation time. If any
 * match lacks a system ID, including a reference resolved to empty, the combined stylesheet is returned as an empty source.
 * </p>
 * <p>
 * When the provider implements the optional {@link SAXTransformerFactory} extension, the returned factory does too. Its {@code newTransformerHandler},
 * {@code newTemplatesHandler} and {@code newXMLFilter} methods produce objects carrying the same guarantees. Otherwise, the factory exposes only the
 * standard {@link TransformerFactory} API.
 * </p>
 *
 * <p>
 * On Java 14 and later, the {@link TemplatesHandler} and {@link TransformerHandler} wrappers forward each {@code ContentHandler.declaration}
 * callback they receive to the provider's handler, preserving the XML version, encoding and standalone values.
 * </p>
 *
 * <p>
 * Filters returned by {@code newXMLFilter} can share a parent reader for successive parses. Configure callbacks on each filter.
 * The filter registers itself as the parent's entity resolver, DTD handler and error handler when you set the parent and before each transformation.
 * The transformer may then install its own DTD handler or error handler on the reader.
 * </p>
 *
 * <p>
 * On an {@link XMLFilter} returned by {@code newXMLFilter}, the {@code http://xml.org/sax/properties/lexical-handler} property registers a
 * {@link org.xml.sax.ext.LexicalHandler} for the transformed output. You can set it before installing a parent reader or content handler. An explicit
 * handler takes precedence over a content handler that also implements {@code LexicalHandler}. Setting the property to {@code null} restores that fallback.
 * </p>
 *
 * <p>
 * Stylesheet compilation uses the {@link URIResolver} set when compilation starts, or when the {@link TemplatesHandler} is created for SAX input.
 * The resulting {@link Templates} retain that resolver and the parser selection for {@link Templates#newTransformer()},
 * {@link SAXTransformerFactory#newTransformerHandler(Templates)} and {@link SAXTransformerFactory#newXMLFilter(Templates)}.
 * Later factory changes apply to new compilations.
 * To override the resolver for a single transformation, use {@link Transformer#setURIResolver(URIResolver)}.
 * </p>
 * <p>
 * Each call to the provider selects the captured resolver on the calling thread. If you supply an {@link XMLReader} in a stylesheet {@link SAXSource},
 * deliver its SAX events on the thread that calls {@code parse}. A provider resolving nested includes or imports on another thread can see the
 * factory's current resolver.
 * </p>
 * <p>
 * This class is not itself a {@link TransformerFactory}, so it inherits none of the static JAXP factory methods. A caller therefore cannot obtain an unsecured
 * factory through this class by calling a method such as {@code newDefaultInstance()}. The secure factories are instances of private nested classes.
 * </p>
 *
 * @see org.apache.commons.xml.secure
 */
public final class SecureTransformerFactory {

    /**
     * Adds the optional SAX methods to the secure standard factory.
     *
     * <p>
     * {@link SecureTransformerHandler} and {@link SecureTemplatesHandler} protect the transformers and templates exposed by the handlers.
     * {@link SecureXMLFilter} runs a {@link SecureTransformer} and supplies a secure input reader when the caller has not set a parent reader.
     * </p>
     */
    private static final class SaxWrapper extends SAXTransformerFactory {

        /**
         * Returns the value, or reports its absence in the TrAX shape.
         *
         * @param <T>   The type of the product.
         * @param value The value an implementation produced.
         * @param what  Name of the missing product, for the message.
         * @return The value, never {@code null}.
         * @throws TransformerConfigurationException Thrown if {@code value} is {@code null}.
         */
        private static <T> T required(final T value, final String what) throws TransformerConfigurationException {
            // Xalan hands back null instead of throwing when the stylesheet failed to compile: XALANJ-2410.
            if (value == null) {
                throw new TransformerConfigurationException("Underlying implementation returned a null " + what + ".");
            }
            return value;
        }

        private final SAXTransformerFactory delegate;
        private final Wrapper standard;

        /**
         * Wraps the same provider for both the standard and SAX entry points so they share the caller's settings and URI resolver.
         *
         * @param delegate    The provider of the SAX extension.
         * @param emptySource The supplier of empty sources, or {@code null} for the default empty DOM.
         */
        private SaxWrapper(final SAXTransformerFactory delegate, final Supplier<Source> emptySource) {
            this.delegate = delegate;
            this.standard = new Wrapper(delegate, emptySource);
        }

        @Override
        public Source getAssociatedStylesheet(final Source source, final String media, final String title, final String charset)
                throws TransformerConfigurationException {
            return standard.getAssociatedStylesheet(source, media, title, charset);
        }

        @Override
        public Object getAttribute(final String name) {
            return standard.getAttribute(name);
        }

        @Override
        public ErrorListener getErrorListener() {
            return standard.getErrorListener();
        }

        @Override
        public boolean getFeature(final String name) {
            return standard.getFeature(name);
        }

        @Override
        public URIResolver getURIResolver() {
            return standard.getURIResolver();
        }

        @Override
        public Templates newTemplates(final Source source) throws TransformerConfigurationException {
            return standard.newTemplates(source);
        }

        @Override
        public TemplatesHandler newTemplatesHandler() throws TransformerConfigurationException {
            final StylesheetCompilation compilation = standard.compilation();
            try (StylesheetCompilation.Scope ignored = compilation.enter()) {
                final TemplatesHandler handler = delegate.newTemplatesHandler();
                return handler == null ? null : new SecureTemplatesHandler(handler, compilation);
            }
        }

        @Override
        public Transformer newTransformer() throws TransformerConfigurationException {
            return standard.newTransformer();
        }

        @Override
        public Transformer newTransformer(final Source source) throws TransformerConfigurationException {
            return standard.newTransformer(source);
        }

        @Override
        public TransformerHandler newTransformerHandler() throws TransformerConfigurationException {
            return secure(delegate.newTransformerHandler());
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public TransformerHandler newTransformerHandler(final Source source) throws TransformerConfigurationException {
            final StylesheetCompilation compilation = standard.compilation();
            try (StylesheetCompilation.Scope ignored = compilation.enter()) {
                final TransformerHandler handler = delegate.newTransformerHandler(SecureSAXParserFactory.secure(source, compilation.overrideDefaultParser));
                return handler == null ? null : new SecureTransformerHandler(handler, compilation.uriResolver, compilation.emptySource,
                        compilation.overrideDefaultParser);
            }
        }

        /**
         * {@inheritDoc}
         *
         * <p>
         * Most implementations reject a {@link Templates} they did not compile, some in the TrAX shape, others by casting it or its Transformer to their
         * own type. Both reach the caller as a {@link TransformerConfigurationException}.
         * </p>
         */
        @Override
        public TransformerHandler newTransformerHandler(final Templates templates) throws TransformerConfigurationException {
            // Implementations:
            // - cast templates.newTransformer() to their own Transformer type, so hand them the wrapped implementation Templates, not the wrapper;
            // - raise NullPointerException for a null argument, except Saxon; rejecting it here keeps that uniform, as on the other methods.
            final SecureTemplates secured = templates instanceof SecureTemplates ? (SecureTemplates) templates : null;
            final Templates unwrapped = secured == null ? Objects.requireNonNull(templates, "templates") : secured.getDelegate();
            try {
                final TransformerHandler handler = delegate.newTransformerHandler(unwrapped);
                return secured == null ? secure(handler) : secured.secure(handler);
            } catch (final ClassCastException e) {
                throw new TransformerConfigurationException("Failed to create a TransformerHandler from a Templates of type "
                        + unwrapped.getClass().getName(), e);
            }
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public XMLFilter newXMLFilter(final Source source) throws TransformerConfigurationException {
            return newXMLFilter(required(newTemplates(source), "Templates"));
        }

        @Override
        public XMLFilter newXMLFilter(final Templates templates) throws TransformerConfigurationException {
            final Transformer transformer = required(templates.newTransformer(), "Transformer");
            return new SecureXMLFilter(transformer instanceof SecureTransformer
                    ? (SecureTransformer) transformer
                    : new SecureTransformer(transformer, getURIResolver(), standard.emptySource, standard.overrideDefaultParser()));
        }

        private TransformerHandler secure(final TransformerHandler handler) {
            return handler == null ? null : new SecureTransformerHandler(handler, getURIResolver(), standard.emptySource, standard.overrideDefaultParser());
        }

        @Override
        public void setAttribute(final String name, final Object value) {
            standard.setAttribute(name, value);
        }

        @Override
        public void setErrorListener(final ErrorListener listener) {
            standard.setErrorListener(listener);
        }

        @Override
        public void setFeature(final String name, final boolean value) throws TransformerConfigurationException {
            standard.setFeature(name, value);
        }

        @Override
        public void setURIResolver(final URIResolver resolver) {
            standard.setURIResolver(resolver);
        }
    }

    /**
     * {@link TransformerFactory} wrapper that rewrites every Source-taking entry point through {@link SecureSAXParserFactory#secure(Source, boolean)} before
     * delegating.
     *
     * <p>
     * Used by providers whose underlying TrAX implementation pulls a new {@code SAXParserFactory.newInstance()} for any Source that is not already a
     * {@link SAXSource} carrying its own {@link XMLReader}, and only sets {@link javax.xml.XMLConstants#FEATURE_SECURE_PROCESSING FSP} on the resulting reader.
     * Wrapping the factory and rewriting the Source upstream guarantees the parse runs through an {@link org.apache.commons.xml.secure}-secured reader instead.
     * </p>
     * <p>
     * Three layers cooperate:
     * </p>
     * <ol>
     *   <li>{@link SecureTransformerFactory} rewrites the Source on every entry point that compiles a stylesheet or transforms a one-shot input.</li>
     *   <li>{@link SecureTemplates} returns a {@link SecureTransformer} from {@link Templates#newTransformer()} so runtime source parsing is also covered, and
     *       restores the factory's URIResolver onto the produced Transformer (which the underlying implementation typically does not propagate through
     *       {@code Templates}).</li>
     *   <li>{@link SecureTransformer} rewrites the Source on every {@link Transformer#transform(Source, javax.xml.transform.Result)} call.</li>
     * </ol>
     *
     * <h2>Caveats</h2>
     * <ul>
     *   <li>A {@link SAXSource} that carries its own {@link XMLReader} is trusted as-is: the caller is expected to supply a secure reader (via
     * {@link SecureSAXParserFactory#newInstance()}) in that case. The same applies to the SAX events a caller feeds into a handler, and to a parent reader a
     *       caller sets on a returned {@link XMLFilter}. The exception is {@code getAssociatedStylesheet} on an engine that drops the reader (Apache Xalan, and
     * the JDK's XSLTC on Java 8): there the document is pre-parsed into a DOM instead, since the reader would otherwise be replaced by the engine's own.</li>
     * </ul>
     */
    private static final class Wrapper extends TransformerFactory {

        /**
         * Whether the delegate recognizes {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER}, probed with a same-value {@code setFeature}:
         * {@code TransformerFactory.getFeature} cannot signal an unrecognized name (it returns {@code false}), while every implementation rejects a
         * {@code setFeature} for a name it does not support (Xalan with {@link TransformerConfigurationException}, Saxon with its own unchecked exception).
         *
         * @param factory The delegate factory.
         * @return Whether the delegate recognizes the feature.
         */
        private static boolean probeOverrideDefaultParser(final TransformerFactory factory) {
            try {
                factory.setFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER,
                        factory.getFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER));
                return true;
            } catch (final Exception e) {
                return false;
            }
        }

        private final TransformerFactory delegate;

        /**
         * Empty-{@link Source} supplier for the resolver floor, threaded onto every produced Templates/Transformer; {@code null} means the default empty DOM.
         */
        private final Supplier<Source> emptySource;

        private final FallbackIgnoreURIResolver floor;

        /**
         * Each factory has its own context so callbacks to another factory or handlers on different threads cannot inherit this compilation's resolver.
         */
        private final ThreadLocal<FallbackIgnoreURIResolver> activeCompilation = new ThreadLocal<>();

        /**
         * Whether the delegate recognizes {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER}; its value is read for each created product, as in the JDK.
         */
        private final boolean supportsOverrideDefaultParser;

        /**
         * Constructs a new instance.
         *
         * @param delegate    The provider to wrap.
         * @param emptySource The supplier of empty sources, or {@code null} for the default empty DOM.
         * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
         */
        private Wrapper(final TransformerFactory delegate, final Supplier<Source> emptySource) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            this.emptySource = emptySource;
            this.supportsOverrideDefaultParser = probeOverrideDefaultParser(delegate);
            this.floor = new FallbackIgnoreURIResolver(null, emptySource, this::overrideDefaultParser, activeCompilation);
            // Compile-time block for xsl:import/xsl:include and document(); a caller-set resolver is routed through the floor rather than replacing it.
            delegate.setURIResolver(floor);
        }

        /**
         * Captures the resolver and parser selection before the provider can call application code.
         *
         * @return The settings for this stylesheet and the transformers it produces.
         */
        private StylesheetCompilation compilation() {
            return new StylesheetCompilation(activeCompilation, getURIResolver(), emptySource, overrideDefaultParser());
        }

        /**
         * Checks the result of an associated stylesheet scan.
         *
         * <p>
         * XSLTC installs the factory's {@link URIResolver} too late for the scan and returns a {@link SAXSource} naming the absolute URI. Compiling that
         * source directly would fetch a stylesheet chosen by the document. Other providers consult the resolver during the scan. Its result can have a
         * different system ID, which serves as the base URI for relative references in the stylesheet.
         * </p>
         *
         * @param associated The delegate's result; {@code null} when no PI matched.
         * @param base       The system ID of the scanned document, the base the href was resolved against.
         * @param resolved   The sources returned by the resolver during this scan, compared by identity.
         * @return The caller resolver's source for an opted-in href, an empty source otherwise, or {@code null} when no PI matched.
         * @throws TransformerConfigurationException Thrown if the floor rejects the href, which it does when {@value SecureException#THROW_ON_UNRESOLVED} is
         * set.
         */
        private Source floorAssociated(final Source associated, final String base, final Set<Source> resolved) throws TransformerConfigurationException {
            if (associated == null || resolved.contains(associated)) {
                return associated;
            }
            if (!resolved.isEmpty() && SaxonProvider.isSaxon(delegate.getClass())) {
                if (resolved.contains(SaxonProvider.unwrap(associated))) {
                    // Preserve the fragment filter that Saxon added after resolution.
                    return associated;
                }
                // Saxon combines multiple matches into an in-memory stylesheet based at the document URI. It generates an import for the literal
                // URI "null" if a match was declined or lacks a system ID. Such a composite cannot be resolved safely.
                final InputSource input = SAXSource.sourceToInputSource(associated);
                if (input != null && input.getCharacterStream() != null) {
                    return resolved.stream().anyMatch(source -> source.getSystemId() == null) ? emptySource.get()
                            : SecureSAXParserFactory.secure(associated, overrideDefaultParser());
                }
            }
            if (associated.getSystemId() == null) {
                return associated;
            }
            try {
                return floor.resolve(associated.getSystemId(), base);
            } catch (final TransformerException e) {
                throw new TransformerConfigurationException("Failed to resolve the associated stylesheet " + associated.getSystemId(), e);
            }
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public Source getAssociatedStylesheet(final Source source, final String media, final String title, final String charset)
                throws TransformerConfigurationException {
            // A source or error listener can start an independent scan while the provider is compiling a stylesheet.
            try (StylesheetCompilation.Scope ignored = StylesheetCompilation.use(activeCompilation, null)) {
                return scanAssociatedStylesheet(source, media, title, charset);
            }
        }

        /**
         * Scans for stylesheet processing instructions using the factory's current resolver.
         *
         * @param source The document to scan.
         * @param media The requested media, or {@code null}.
         * @param title The requested title, or {@code null}.
         * @param charset The requested character set, or {@code null}.
         * @return The associated stylesheet, or {@code null} if none matched.
         * @throws TransformerConfigurationException If scanning or resolving the stylesheet fails.
         */
        private Source scanAssociatedStylesheet(final Source source, final String media, final String title, final String charset)
                throws TransformerConfigurationException {
            // Xalan's getAssociatedStylesheet drops a SAXSource's reader and self-provisions its own to scan for xml-stylesheet PIs (XALANJ-2849), and the
            // JDK's XSLTC did the same before 8u162; hand those a DOM so no parser but ours ever sees the document.
            final boolean xalan = TransformerFactories.isXalan(delegate);
            final Source secure = xalan || TransformerFactories.JAVA_8 ? secureSourceToDom(source)
                    : SecureSAXParserFactory.secure(source, overrideDefaultParser());
            // Xalan resolves candidates before filtering by media or title and retains the matches itself. Keep only weak references so discarded
            // stylesheets and their readers can be collected during the scan. A system ID alone cannot identify the caller's in-memory stylesheet.
            final List<WeakReference<Source>> candidates = new ArrayList<>();
            final Map<Source, XMLReader> resolved = new IdentityHashMap<>();
            final Consumer<Source> recorder = xalan ? stylesheet -> candidates.add(new WeakReference<>(stylesheet))
                    : stylesheet -> resolved.putIfAbsent(stylesheet, stylesheet instanceof SAXSource ? ((SAXSource) stylesheet).getXMLReader() : null);
            // A transformer created inside the caller's resolver can inherit the installed resolver. Keep the floor in place throughout the scan.
            final Consumer<Source> previous = floor.setAssociatedSourceRecorder(recorder);
            final Source associated;
            try {
                associated = delegate.getAssociatedStylesheet(secure, media, title, charset);
            } finally {
                floor.setAssociatedSourceRecorder(previous);
                // Saxon replaces the reader on each SAXSource it selects. Restore the original reader even when a later lookup failed.
                resolved.forEach((stylesheet, reader) -> {
                    if (stylesheet instanceof SAXSource && ((SAXSource) stylesheet).getXMLReader() != reader) {
                        ((SAXSource) stylesheet).setXMLReader(reader);
                    }
                });
            }
            if (xalan && candidates.stream().anyMatch(candidate -> candidate.get() == associated)) {
                return associated;
            }
            return floorAssociated(associated, secure.getSystemId(), resolved.keySet());
        }

        @Override
        public Object getAttribute(final String name) {
            return delegate.getAttribute(name);
        }

        @Override
        public ErrorListener getErrorListener() {
            return delegate.getErrorListener();
        }

        @Override
        public boolean getFeature(final String name) {
            return !isUnsupportedSaxFeature(name) && delegate.getFeature(name);
        }

        @Override
        public URIResolver getURIResolver() {
            return floor.getDelegate();
        }

        /**
         * Tests whether the feature requires SAX methods that the provider does not expose.
         *
         * <p>
         * A basic provider can forward feature requests to a SAX-capable engine. No setting can add the engine's handler or filter methods to the provider.
         * </p>
         *
         * @param name The feature name.
         * @return Whether the factory lacks the required SAX extension.
         */
        private boolean isUnsupportedSaxFeature(final String name) {
            return !(delegate instanceof SAXTransformerFactory)
                    && (SAXTransformerFactory.FEATURE.equals(name) || SAXTransformerFactory.FEATURE_XMLFILTER.equals(name));
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public Templates newTemplates(final Source source) throws TransformerConfigurationException {
            // newTemplates() should never return null for a specification-compliant factory.
            final StylesheetCompilation compilation = compilation();
            try (StylesheetCompilation.Scope ignored = compilation.enter()) {
                return compilation.secure(delegate.newTemplates(SecureSAXParserFactory.secure(source, compilation.overrideDefaultParser)));
            }
        }

        @Override
        public Transformer newTransformer() throws TransformerConfigurationException {
            // Identity transformer: still parses runtime sources, so wrap it to secure Transformer.transform(Source, Result).
            // newTransformer() should never return null for a specification-compliant factory.
            final Transformer transformer = delegate.newTransformer();
            return transformer == null ? null : new SecureTransformer(transformer, getURIResolver(), emptySource, overrideDefaultParser());
        }

        /**
         * {@inheritDoc}
         *
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         */
        @Override
        public Transformer newTransformer(final Source source) throws TransformerConfigurationException {
            // newTransformer() should never return null for a specification-compliant factory.
            final StylesheetCompilation compilation = compilation();
            try (StylesheetCompilation.Scope ignored = compilation.enter()) {
                final Transformer transformer = delegate.newTransformer(SecureSAXParserFactory.secure(source, compilation.overrideDefaultParser));
                return transformer == null ? null : new SecureTransformer(transformer, compilation.uriResolver, emptySource, compilation.overrideDefaultParser);
            }
        }

        /**
         * Tests whether parsers should be instantiated via {@code newInstance()} instead of {@code newDefaultInstance()}.
         *
         * <p>
         * The JDK implementation of {@link TransformerFactory} uses the JDK parsers while {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} is unset
         * or {@code false}.
         * </p>
         *
         * @return {@code true} if parsers should be created via {@code newInstance()}.
         */
        private boolean overrideDefaultParser() {
            return !supportsOverrideDefaultParser || delegate.getFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER);
        }

        /**
         * Parses a stream or SAX source into a DOM through a secure, namespace-aware {@link javax.xml.parsers.DocumentBuilder} and returns a {@link DOMSource}
         * carrying its system ID, so the consumer walks the tree instead of provisioning its own reader. Any other source is left to
         * {@link SecureSAXParserFactory#secure(Source, boolean)}.
         *
         * <p>
         * A {@link SAXSource} carrying the caller's own reader is pre-parsed here too, unlike everywhere else in this class: an engine that reaches this
         * method drops that reader anyway, so honoring it is not among the options; the choice is only between this parse and the engine's unsecured one.
         * </p>
         *
         * @param source The source to scan for an associated stylesheet.
         * @return A {@link DOMSource} for a stream or SAX source, otherwise the result of {@link SecureSAXParserFactory#secure(Source, boolean)}.
         * @throws TransformerConfigurationException Thrown if the source cannot be parsed.
         * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
         *                                   configuration error} or if the implementation is not available or cannot be instantiated.
         * @throws SecureException Thrown if a (non-Android) factory cannot support the secure processing feature
         * {@link XMLConstants#FEATURE_SECURE_PROCESSING}.
         */
        private Source secureSourceToDom(final Source source) throws TransformerConfigurationException {
            if (source instanceof StreamSource || source instanceof SAXSource) {
                final InputSource inputSource = SAXSource.sourceToInputSource(source);
                if (inputSource != null) {
                    try {
                        final DocumentBuilderFactory factory = SecureDocumentBuilderFactory.newNSInstance(overrideDefaultParser());
                        final Document document = factory.newDocumentBuilder().parse(inputSource);
                        return new DOMSource(document, inputSource.getSystemId());
                    } catch (final ParserConfigurationException | SAXException | IOException e) {
                        throw new TransformerConfigurationException("Failed to parse the source for associated-stylesheet lookup", e);
                    }
                }
            }
            return SecureSAXParserFactory.secure(source, overrideDefaultParser());
        }

        @Override
        public void setAttribute(final String name, final Object value) {
            delegate.setAttribute(name, value);
        }

        @Override
        public void setErrorListener(final ErrorListener listener) {
            delegate.setErrorListener(listener);
        }

        @Override
        public void setFeature(final String name, final boolean value) throws TransformerConfigurationException {
            if (isUnsupportedSaxFeature(name)) {
                throw new TransformerConfigurationException("Unsupported SAX transformer factory feature " + name);
            }
            delegate.setFeature(name, value);
        }

        @Override
        public void setURIResolver(final URIResolver resolver) {
            floor.setDelegate(resolver);
        }
    }

    /**
     * Returns a new, secure {@link TransformerFactory} of the system-default implementation.
     * <p>
     * Obtained from {@code TransformerFactory.newDefaultInstance()} where the platform provides it (Java 9 or later), and by instantiating the JDK's built-in
     * implementation directly on Java 8.
     * </p>
     *
     * @return A secure factory.
     * @throws IllegalStateException                Thrown if a required secure setting cannot be applied to the underlying implementation.
     * @throws TransformerFactoryConfigurationError Thrown if the running platform provides neither {@code newDefaultInstance()} nor the JDK's built-in
     *                                                implementation (for example, Android).
     */
    public static TransformerFactory newDefaultInstance() {
        return secure(TransformerFactories.newDefaultInstance());
    }

    /**
     * Returns a new, secure {@link TransformerFactory}.
     *
     * @return A secure factory.
     * @throws IllegalStateException Thrown if a required secure setting cannot be applied to the underlying implementation.
     */
    public static TransformerFactory newInstance() {
        return secure(TransformerFactory.newInstance());
    }

    /**
     * Returns a new, secure {@link TransformerFactory} of the given implementation class.
     *
     * @param factoryClassName The fully qualified class name of the {@link TransformerFactory} implementation.
     * @param classLoader      The class loader used to load the factory class; {@code null} means the current thread's context class loader.
     * @return A secure factory.
     * @throws IllegalStateException                Thrown if a required secure setting cannot be applied to the underlying implementation.
     * @throws TransformerFactoryConfigurationError Thrown if {@code factoryClassName} is {@code null} or the factory class cannot be loaded or instantiated.
     */
    public static TransformerFactory newInstance(final String factoryClassName, final ClassLoader classLoader) {
        return secure(TransformerFactory.newInstance(factoryClassName, classLoader));
    }

    /**
     * Applies capability-driven secure settings to any {@link TransformerFactory} on the classpath.
     *
     * <p>
     * All providers use the standard {@link Wrapper}. Providers that implement {@link SAXTransformerFactory} also use {@link SaxWrapper} for handlers
     * and filters.
     * </p>
     * <ul>
     * <li><strong>Saxon</strong> ({@code net.sf.saxon}): recognized by package prefix and handed to {@link SaxonProvider#configure(TransformerFactory)} for the
     *         channels the standard JAXP knobs cannot close (reflection-based extension functions, the collection finder, the internal SAX parser). It is then
     *         wrapped like every other implementation to install the {@link FallbackIgnoreURIResolver} floor; the only
     *         difference is the empty-{@link Source} shape the floor returns, {@code EmptySource} for Saxon rather than the default empty DOM document.</li>
     * <li><strong>FSP</strong> ({@link XMLConstants#FEATURE_SECURE_PROCESSING}): required. On XSLTC it enables the runtime evaluator limits; on Xalan it
     * disables         reflection-based extension functions.</li>
     *     <li><strong>{@link FallbackIgnoreURIResolver} floor</strong>: required. An ignore-all {@link URIResolver} floor, installed by
     *         the nested wrapper and carried onto every produced {@link Transformer}, resolves {@code xsl:import}/{@code xsl:include} at compile
     * time and {@code document()} at runtime to an empty document, the one channel both XSLTC and Xalan route through. A caller-set {@link URIResolver} is
     *         routed through the floor rather than replacing it, so a caller can opt a specific URI in but cannot reopen the fetch.</li>
     *     <li><strong>The nested wrapper</strong>: required. Both implementations fall back to {@code SAXParserFactory.newInstance()} to parse a
     * stylesheet or source document that does not carry its own reader, and only set FSP on it; wrapping the factory rewrites every {@link Source} through an
     *         {@link org.apache.commons.xml.secure}-secured reader instead.</li>
     * </ul>
     *
     * @param factory The factory to secure; never {@code null}.
     * @return a secure factory.
     */
    static TransformerFactory secure(final TransformerFactory factory) {
        // Required: enables secure processing (XSLTC runtime limits; Xalan's extension-function block).
        setFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        final boolean saxon = SaxonProvider.isSaxon(factory.getClass());
        final TransformerFactory provider = saxon ? SaxonProvider.configure(factory) : factory;
        final Supplier<Source> emptySource = saxon ? SaxonProvider.emptySourceSupplier() : null;
        // Accepting SAXSource input does not require a provider to implement the optional handler and filter API.
        return provider instanceof SAXTransformerFactory ? new SaxWrapper((SAXTransformerFactory) provider, emptySource) : new Wrapper(provider, emptySource);
    }

    private static void setFeature(final TransformerFactory factory, final String feature, final boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (final Exception e) {
            throw SecureException.featureFailed(feature, factory, e);
        }
    }

    private SecureTransformerFactory() {
        // static only
    }
}

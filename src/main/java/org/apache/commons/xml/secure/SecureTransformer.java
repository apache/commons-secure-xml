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
import java.util.Properties;
import java.util.function.Supplier;

import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.URIResolver;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamSource;

import org.xml.sax.InputSource;

/**
 * {@link Transformer} wrapper that supplies a secure reader for stream inputs and SAX inputs without a reader. It keeps an ignore-all
 * {@link URIResolver} floor so runtime {@code document()} calls the caller does not resolve return empty.
 * <p>
 * The floor is installed on the delegate transformer at construction, seeded with the resolver the delegate already carried, or with the factory's
 * compile-time resolver where it carried none; {@link #setURIResolver(URIResolver)} routes a caller's resolver through it rather than replacing it, so the
 * block cannot be dropped. {@link #reset()} re-establishes the floor with that same seed, matching the just-constructed state.
 * </p>
 */
final class SecureTransformer extends Transformer {

    private final Transformer delegate;

    /**
     * URIResolver the floor is seeded with, both at construction and again on {@link #reset()}: the one the delegate carried, else the factory's compile-time
     * snapshot.
     */
    private final URIResolver initialUriResolver;

    private final FallbackIgnoreURIResolver floor;

    /**
     * Snapshot of the factory's {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} outcome at creation, just as the JDK copies the feature onto the
     * transformers it creates.
     */
    final boolean overrideDefaultParser;

    /**
     * Constructs a new instance.
     *
     * @param delegate         The delegate to wrap; must not be {@code null}.
     * @param factoryUriResolver The factory's compile-time URIResolver snapshot, used where the delegate carries none of its own; may be {@code null}.
     * @param emptySource      The empty-{@link Source} supplier for the produced Transformers; {@code null} for the default empty DOM document.
     * @param overrideDefaultParser whether the source rewrites should use the pluggable parser lookup instead of the platform's built-in parser.
     * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
     */
    SecureTransformer(final Transformer delegate, final URIResolver factoryUriResolver, final Supplier<Source> emptySource,
            final boolean overrideDefaultParser) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.overrideDefaultParser = overrideDefaultParser;
        // A caller may have configured the delegate before it reached us; chain the floor onto that resolver rather than dropping it. A floor already there
        // came from this library, so it is the factory's resolver that seeds the new one.
        final URIResolver carried = delegate.getURIResolver();
        this.initialUriResolver = carried == null || carried instanceof FallbackIgnoreURIResolver ? factoryUriResolver : carried;
        this.floor = new FallbackIgnoreURIResolver(initialUriResolver, emptySource, () -> overrideDefaultParser);
        delegate.setURIResolver(floor);
    }

    @Override
    public void clearParameters() {
        delegate.clearParameters();
    }

    @Override
    public ErrorListener getErrorListener() {
        return delegate.getErrorListener();
    }

    @Override
    public Properties getOutputProperties() {
        return delegate.getOutputProperties();
    }

    @Override
    public String getOutputProperty(final String name) {
        return delegate.getOutputProperty(name);
    }

    @Override
    public Object getParameter(final String name) {
        return delegate.getParameter(name);
    }

    @Override
    public URIResolver getURIResolver() {
        return floor.getDelegate();
    }

    @Override
    public void reset() {
        delegate.reset();
        floor.setDelegate(initialUriResolver);
        delegate.setURIResolver(floor);
    }

    @Override
    public void setErrorListener(final ErrorListener listener) {
        delegate.setErrorListener(listener);
    }

    @Override
    public void setOutputProperties(final Properties properties) {
        delegate.setOutputProperties(properties);
    }

    @Override
    public void setOutputProperty(final String name, final String value) {
        delegate.setOutputProperty(name, value);
    }

    @Override
    public void setParameter(final String name, final Object value) {
        delegate.setParameter(name, value);
    }

    @Override
    public void setURIResolver(final URIResolver resolver) {
        floor.setDelegate(resolver);
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * Converting an empty {@link StreamSource} to a {@link SAXSource} would ask the parser to read a missing system ID. A fresh document node
     * lets the stylesheet match {@code /} even when there is no document element.
     * </p>
     *
     * @throws IllegalStateException     Thrown if the underlying implementation cannot provide a secure reader or create an empty document.
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service configuration error} or
     *                                   if the implementation is not available or cannot be instantiated.
     */
    @Override
    public void transform(final Source xmlSource, final Result outputTarget) throws TransformerException {
        final Source source;
        if (xmlSource instanceof StreamSource) {
            // Capture lazy getters once. StreamSource.isEmpty() can reset a supplied stream and is unavailable on Java 8.
            final InputSource input = SAXSource.sourceToInputSource(xmlSource);
            if (input.getByteStream() == null && input.getCharacterStream() == null && input.getSystemId() == null && input.getPublicId() == null) {
                source = FallbackIgnoreURIResolver.newEmptyDOMSource(overrideDefaultParser);
            } else {
                source = new SAXSource(SecureSAXParserFactory.newXMLReader(overrideDefaultParser), input);
            }
        } else {
            source = SecureSAXParserFactory.secure(xmlSource, overrideDefaultParser);
        }
        delegate.transform(source, outputTarget);
    }
}

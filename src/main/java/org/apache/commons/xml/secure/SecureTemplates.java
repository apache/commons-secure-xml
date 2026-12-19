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

import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.URIResolver;
import javax.xml.transform.sax.TransformerHandler;

/**
 * Preserves the compile-time {@link URIResolver} for both transformers and SAX transformer handlers created from these {@link Templates}.
 * <p>
 * Both Apache Xalan 2.7 and stock-JDK XSLTC fail to propagate the factory's URIResolver through {@code Templates.newTransformer()}: the produced runtime
 * Transformer has a null URIResolver unless the caller sets one, leaving runtime {@code document()} calls unguarded. Snapshotting the resolver at compile time
 * and restoring it onto the runtime Transformer matches the JAXP-conformant expectation that the factory's resolver is the default for any Transformer the
 * factory ultimately produces.
 * </p>
 */
final class SecureTemplates implements Templates {

    private final Templates delegate;

    /**
     * Compile-time URIResolver snapshot; the underlying implementation does not propagate the factory's resolver onto Transformers obtained from Templates.
     */
    private final URIResolver factoryUriResolver;

    /**
     * Empty-{@link Source} supplier for the produced Transformer's floor; {@code null} means the default empty DOM.
     */
    private final Supplier<Source> emptySource;

    /**
     * Snapshot of the factory's {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} outcome, carried onto every produced Transformer and self-provisioned
     * filter reader.
     */
    final boolean overrideDefaultParser;

    /**
     * Constructs a new instance.
     *
     * @param delegate         The delegate to wrap; must not be {@code null}.
     * @param factoryUriResolver The factory's compile-time URIResolver snapshot to restore onto Transformers produced from the compiled Templates; may be
     * {@code null}.
     * @param emptySource      The empty-{@link Source} supplier for the produced Transformers.
     * @param overrideDefaultParser whether the produced Transformers' source rewrites should use the pluggable parser lookup instead of the platform's built-in
     * parser.
     * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
     */
    SecureTemplates(final Templates delegate, final URIResolver factoryUriResolver, final Supplier<Source> emptySource, final boolean overrideDefaultParser) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.factoryUriResolver = factoryUriResolver;
        this.emptySource = emptySource;
        this.overrideDefaultParser = overrideDefaultParser;
    }

    /**
     * Gets the wrapped {@link Templates} implementation for factory methods whose implementations cast {@code newTransformer()} to their own type.
     *
     * @return the wrapped {@link Templates} implementation, never {@code null}.
     */
    Templates getDelegate() {
        return delegate;
    }

    @Override
    public Properties getOutputProperties() {
        return delegate.getOutputProperties();
    }

    @Override
    public Transformer newTransformer() throws TransformerConfigurationException {
        final Transformer transformer = delegate.newTransformer();
        // Some implementations return null rather than throw, so preserve the delegate's behavior instead of enforcing the contract.
        // For example, https://issues.apache.org/jira/browse/XALANJ-2410
        return transformer != null ? new SecureTransformer(transformer, factoryUriResolver, emptySource, overrideDefaultParser) : null;
    }

    /**
     * Applies the same compile-time settings to a handler as to a transformer created directly from these templates.
     *
     * @param handler The provider's handler, which may be {@code null} on failure.
     * @return The secured handler, or {@code null} if the provider returned none.
     */
    TransformerHandler secure(final TransformerHandler handler) {
        return handler == null ? null : new SecureTransformerHandler(handler, factoryUriResolver, emptySource, overrideDefaultParser);
    }
}

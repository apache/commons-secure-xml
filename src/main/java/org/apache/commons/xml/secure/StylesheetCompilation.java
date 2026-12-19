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

import java.util.function.Supplier;

import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.URIResolver;

/**
 * Captures the factory settings used to resolve stylesheet references.
 *
 * <p>
 * The JDK keeps the resolver object supplied to a templates handler. Xalan consults the factory during SAX events and Saxon can defer compilation until
 * {@code getTemplates()}. Keep the same resolver installed on the provider and select this snapshot only while it processes this stylesheet.
 * </p>
 */
final class StylesheetCompilation {

    /**
     * Restores the enclosing compilation without introducing a checked exception into SAX callbacks.
     */
    @FunctionalInterface
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Selects a resolver for one provider call, or suspends an enclosing compilation for an independent stylesheet scan.
     *
     * @param active The factory's current compilation resolver on each thread.
     * @param resolver The resolver for this call, or {@code null} to use the current factory settings.
     * @return The scope to close when the provider returns or throws.
     */
    static Scope use(final ThreadLocal<FallbackIgnoreURIResolver> active, final FallbackIgnoreURIResolver resolver) {
        final FallbackIgnoreURIResolver previous = active.get();
        active.set(resolver);
        return () -> {
            if (previous == null) {
                active.remove();
            } else {
                active.set(previous);
            }
        };
    }

    private final ThreadLocal<FallbackIgnoreURIResolver> active;
    private final FallbackIgnoreURIResolver snapshot;
    final URIResolver uriResolver;
    final Supplier<Source> emptySource;
    final boolean overrideDefaultParser;

    /**
     * Captures the settings before the provider receives the first stylesheet event.
     *
     * @param active The factory's current compilation resolver on each thread.
     * @param uriResolver The caller's resolver, or {@code null} for no external resources.
     * @param emptySource The supplier of empty sources, or {@code null} for an empty DOM.
     * @param overrideDefaultParser Whether to use the configured parser provider.
     */
    StylesheetCompilation(final ThreadLocal<FallbackIgnoreURIResolver> active, final URIResolver uriResolver, final Supplier<Source> emptySource,
            final boolean overrideDefaultParser) {
        this.active = active;
        this.uriResolver = uriResolver;
        this.emptySource = emptySource;
        this.overrideDefaultParser = overrideDefaultParser;
        snapshot = new FallbackIgnoreURIResolver(uriResolver, emptySource, () -> overrideDefaultParser);
    }

    /**
     * Selects this stylesheet's resolver for one provider call. A SAX stream may be interrupted or interleaved with another handler's events.
     *
     * @return The scope to close when the provider returns or throws.
     */
    Scope enter() {
        return use(active, snapshot);
    }

    /**
     * Preserves the same settings for transformers created after compilation has finished.
     *
     * @param templates The provider's result, which can be {@code null} before the last SAX event or after a compilation error.
     * @return The secured templates, or {@code null} if the provider returned none.
     */
    Templates secure(final Templates templates) {
        return templates == null ? null : new SecureTemplates(templates, uriResolver, emptySource, overrideDefaultParser);
    }
}

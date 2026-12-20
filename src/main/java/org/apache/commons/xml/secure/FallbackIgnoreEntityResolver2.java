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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.Supplier;

import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;

/**
 * Entity resolver that consults an optional caller-supplied resolver and ignores (resolves to empty) whatever the caller does not resolve.
 * <p>
 * The canonical secure floor, and the entity-resolution counterpart of the JAXP 1.5 {@code ACCESS_EXTERNAL_*} properties. Every floor
 * ({@link FallbackIgnoreLSResourceResolver}, {@link FallbackIgnoreURIResolver} and {@link FallbackIgnoreXMLResolver}) shares two defining properties:
 * </p>
 * <ol>
 * <li><strong>Non-removable, and it wraps the resolver the caller sets.</strong> The secure wrappers install one and route a caller-set resolver through
 * {@code setDelegate} rather than letting it replace the floor, so the caller's resolver is consulted first but cannot remove the floor underneath it.</li>
 * <li><strong>It supplies the default action for a lookup the caller's resolver does not resolve</strong> (a {@code null} return, or no caller resolver at
 * all). This is where a floor departs from stock JAXP: normally an unresolved lookup falls back to the processor's built-in resolution and the resource is
 * <em>fetched</em>; a floor instead resolves it to <em>empty</em> content, so the parse continues without the external fetch and without a leak.</li>
 * </ol>
 * <p>
 * The secure DOM and SAX wrappers install one of these and, when the caller sets their own {@link EntityResolver}, route it through {@link #setDelegate}
 * rather than letting it replace the floor. A caller therefore opts a specific resource in by returning a non-{@code null} {@link InputSource} from their
 * resolver; anything they leave unresolved (a {@code null} return, or no caller resolver at all) goes to {@link #onUnresolved}, which returns empty content by
 * default.
 * </p>
 */
final class FallbackIgnoreEntityResolver2 extends DefaultHandler2 {

    private static final byte[] EMPTY = {};

    /**
     * Supplies the default base for a four-argument callback or schema redirect with a missing or relative base URI.
     *
     * <p>
     * SAX specifies no default base URI. <a href="https://www.rfc-editor.org/rfc/rfc3986.html#section-5.1.4">RFC 3986, section 5.1.4</a> leaves that choice
     * to the application. For a stream without a system identifier, the JDK parser and Apache Xerces both use the working directory as the default base
     * when calling a plain {@link EntityResolver}. The supplier avoids a directory lookup when the identifier or base URI is already absolute.
     * </p>
     */
    static final Supplier<URI> WORKING_DIRECTORY = () -> Paths.get("").toUri();

    /**
     * Resolves an entity's system identifier against its base URI without opening the resource.
     *
     * @param baseURI  The base URI to resolve against, or {@code null} if none is available.
     * @param systemId The system identifier, possibly relative to {@code baseURI}.
     * @param defaultBase Supplies the default base, or {@code null} if the parser used the two-argument callback.
     * @return The absolute system identifier, or {@code systemId} unchanged if resolution is impossible.
     */
    private static String absolutize(final String baseURI, final String systemId, final Supplier<URI> defaultBase) {
        final String absolute = absoluteSystemId(baseURI, systemId, defaultBase);
        return absolute != null ? absolute : systemId;
    }

    /**
     * Resolves a system identifier without opening the resource. A resolver redirect needs a definite location because a SAX reader
     * could otherwise resolve a relative identifier against the original document.
     *
     * @param baseURI The supplied base URI, or {@code null}.
     * @param systemId The system identifier.
     * @param defaultBase Supplies the working directory URI with or without a trailing slash, or {@code null} for no default.
     * @return The absolute system identifier, or {@code null} if resolution is impossible.
     */
    static String absoluteSystemId(final String baseURI, final String systemId, final Supplier<URI> defaultBase) {
        if (systemId == null) {
            return null;
        }
        try {
            // XML system literals can contain spaces. Leave existing percent escapes intact.
            final URI system = new URI(systemId.replace(" ", "%20"));
            if (system.isAbsolute()) {
                return system.toString();
            }
            URI base = baseURI == null ? null : new URI(baseURI.replace(" ", "%20"));
            if (base == null || !base.isAbsolute()) {
                if (defaultBase == null) {
                    return null;
                }
                final URI location;
                try {
                    location = defaultBase.get();
                } catch (final SecurityException e) {
                    // If access to user.dir is denied, the plain resolver can still handle the original identifier.
                    return null;
                }
                // Path.toUri() can omit the trailing slash if it cannot confirm that the working directory exists.
                final URI directory = location.getRawPath().endsWith("/") ? location : new URI(location + "/");
                base = base == null ? directory : new URI(resolveHierarchical(directory, base));
            }
            if (!base.isOpaque()) {
                return resolveHierarchical(base, system);
            }
            if (!"jar".equalsIgnoreCase(base.getScheme())) {
                return null;
            }
            // URI.resolve cannot resolve against an opaque jar: URI. Only the entry path after '!' is hierarchical.
            final String jar = base.getRawSchemeSpecificPart();
            // JarURLConnection splits at the first "!/". Further occurrences can belong to the entry name or query.
            final int separator = jar.indexOf("!/");
            if (separator < 0 || !new URI(jar.substring(0, separator)).isAbsolute()) {
                return null;
            }
            return base.getScheme() + ":" + jar.substring(0, separator + 1) + resolvePath(jar.substring(separator + 1), system.toString());
        } catch (final URISyntaxException e) {
            return null;
        }
    }

    /**
     * Asks an extended resolver for a synthetic external subset. A {@code null} answer means there is no subset to add.
     *
     * @param resolver the caller's resolver, or {@code null}.
     * @param name the document element name.
     * @param baseURI the document's base URI.
     * @return the supplied subset, or {@code null}.
     * @throws SAXException if the resolver reports a SAX error.
     * @throws IOException if the resolver reports an I/O error.
     */
    static InputSource getExternalSubset(final EntityResolver resolver, final String name, final String baseURI) throws SAXException, IOException {
        return resolver instanceof EntityResolver2 ? ((EntityResolver2) resolver).getExternalSubset(name, baseURI) : null;
    }

    /**
     * Resolves a relative reference against a hierarchical base under <a href="https://www.rfc-editor.org/rfc/rfc3986.html#section-5.2.2">RFC 3986,
     * section 5.2.2</a>. {@link URI#resolve(URI)} can drop the last path segment for an empty or query-only reference and collapse adjacent slashes.
     *
     * @param base The absolute base URI.
     * @param system The relative system identifier with spaces escaped.
     * @return The absolute system identifier.
     */
    private static String resolveHierarchical(final URI base, final URI system) {
        final String reference = system.toString();
        final boolean replacesAuthority = reference.startsWith("//");
        final URI source = replacesAuthority ? system : base;
        // Use raw components to preserve percent escapes. URI reports a null authority for both file:///dir and file:/dir.
        final String raw = source.getRawSchemeSpecificPart();
        final String authority = raw.startsWith("//") ? "//" + Objects.toString(source.getRawAuthority(), "") : "";
        final String resolved = replacesAuthority ? resolvePath("", reference.substring(authority.length()))
                : resolvePath(raw.substring(authority.length()), reference);
        // Removing dot segments can expose a leading double slash. Keep it in the path instead of introducing a host.
        final String prefix = authority.isEmpty() && resolved.startsWith("//") ? "/." : authority;
        return base.getScheme() + ":" + prefix + resolved;
    }

    /**
     * Resolves a path within a hierarchical URI or a JAR, keeping parent directory references within the root.
     *
     * @param basePath The raw absolute path, possibly empty, including any query.
     * @param reference The reference after any scheme and authority, with spaces escaped.
     * @return The resolved path with any query and fragment.
     */
    private static String resolvePath(final String basePath, final String reference) {
        if (reference.isEmpty() || reference.startsWith("#")) {
            return basePath + reference;
        }
        final int query = basePath.indexOf('?');
        final String base = query < 0 ? basePath : basePath.substring(0, query);
        if (reference.startsWith("?")) {
            return base + reference;
        }
        final String directory = base.isEmpty() ? "/" : base.substring(0, base.lastIndexOf('/') + 1);
        final String target = reference.startsWith("/") ? reference : directory + reference;
        if (!target.contains("/.")) {
            return target;
        }
        // URI.normalize collapses adjacent slashes, but dir//info.dtd and dir/info.dtd can identify different resources.
        final String path = target.split("[?#]", 2)[0];
        final Deque<String> segments = new ArrayDeque<>();
        for (final String segment : path.substring(1).split("/", -1)) {
            if ("..".equals(segment)) {
                segments.pollLast();
            } else if (!".".equals(segment)) {
                segments.addLast(segment);
            }
        }
        if (path.endsWith("/.") || path.endsWith("/..")) {
            segments.addLast("");
        }
        return "/" + String.join("/", segments) + target.substring(path.length());
    }

    /**
     * Forwards a four-argument callback without applying the fallback.
     *
     * <p>
     * {@link EntityResolver2#resolveEntity(String, String, String, String)} accepts a relative system identifier and specifies an absolute or {@code null}
     * base URI. Pass both arguments through unchanged to an extended resolver. SAX requires the parser to resolve a URL fully before calling
     * {@link EntityResolver#resolveEntity(String, String)}. For that callback, use {@link #WORKING_DIRECTORY} when the base is {@code null}.
     * As a defensive measure, resolve a relative base against that directory first.
     * </p>
     *
     * @param resolver the caller's resolver, or {@code null}.
     * @param name the entity name.
     * @param publicId the public identifier.
     * @param baseURI the base URI for relative references.
     * @param systemId the system identifier as supplied by the parser.
     * @return the resolver's answer, or {@code null} if unresolved.
     * @throws SAXException if the resolver reports a SAX error.
     * @throws IOException if the resolver reports an I/O error.
     */
    static InputSource resolveWithDelegate(final EntityResolver resolver, final String name, final String publicId, final String baseURI, final String systemId)
            throws SAXException, IOException {
        if (resolver instanceof EntityResolver2) {
            return ((EntityResolver2) resolver).resolveEntity(name, publicId, baseURI, systemId);
        }
        return resolver == null ? null : resolver.resolveEntity(publicId, absolutize(baseURI, systemId, WORKING_DIRECTORY));
    }

    /**
     * Caller-supplied resolver consulted first, or {@code null} for a pure ignore-all floor.
     */
    private EntityResolver delegate;

    /**
     * Constructs a new ignore-all floor with an optional caller-supplied resolver.
     *
     * @param delegate The caller-supplied resolver, or {@code null} for a pure ignore-all floor.
     */
    FallbackIgnoreEntityResolver2(final EntityResolver delegate) {
        this.delegate = delegate;
    }

    /**
     * Gets the delegate provided by the constructor or set by {@link #setDelegate}, or {@code null}.
     *
     * @return The delegate provided by the constructor or set by {@link #setDelegate}, or {@code null}.
     */
    EntityResolver getDelegate() {
        return delegate;
    }

    @Override
    public InputSource getExternalSubset(final String name, final String baseURI) throws SAXException, IOException {
        return getExternalSubset(delegate, name, baseURI);
    }

    /**
     * Outcome when neither the caller delegate nor this resolver provides the entity. Resolves to empty content by default, so the external resource is neither
     * fetched nor leaked and the parse continues with no replacement text. The returned source echoes the requested identifiers, resolving the system ID
     * when possible. Xerces still derives the entity's base URI from the system ID even when reading the empty byte stream.
     *
     * @param name     The entity name, or {@code null} if unavailable.
     * @param publicId The public identifier, or {@code null} if none.
     * @param baseURI  The base URI for relative resolution, or {@code null}.
     * @param systemId The system identifier of the unresolved entity.
     * @param defaultBase Supplies the default base, or {@code null} if the parser used the two-argument callback.
     * @return an empty {@link InputSource} carrying the requested identifiers.
     * @throws SAXException Thrown when {@value SecureException#THROW_ON_UNRESOLVED} is set: unresolved references are rejected instead of resolved to empty.
     */
    private InputSource onUnresolved(final String name, final String publicId, final String baseURI, final String systemId, final Supplier<URI> defaultBase)
            throws SAXException {
        if (SecureException.throwOnUnresolved()) {
            throw new SAXException(SecureException.forbidden(name, null, publicId, systemId, baseURI));
        }
        final InputSource empty = new InputSource(new ByteArrayInputStream(EMPTY));
        empty.setPublicId(publicId);
        empty.setSystemId(absolutize(baseURI, systemId, defaultBase));
        return empty;
    }

    @Override
    public InputSource resolveEntity(final String publicId, final String systemId) throws SAXException, IOException {
        // The JDK can pass a relative literal for a nested parameter entity. This callback omits the declaring DTD's base, so do not guess one.
        final InputSource resolved = delegate == null ? null : delegate.resolveEntity(publicId, absolutize(null, systemId, null));
        return resolved != null ? resolved : onUnresolved(null, publicId, null, systemId, null);
    }

    @Override
    public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId)
            throws SAXException, IOException {
        final InputSource resolved = resolveWithDelegate(delegate, name, publicId, baseURI, systemId);
        return resolved != null ? resolved : onUnresolved(name, publicId, baseURI, systemId, WORKING_DIRECTORY);
    }

    /**
     * Sets the caller resolver consulted ahead of the floor.
     *
     * <p>
     * A single floor instance can back successive {@code setEntityResolver} calls.
     * </p>
     *
     * @param delegate The caller-supplied resolver, or {@code null} for a pure ignore-all floor.
     */
    void setDelegate(final EntityResolver delegate) {
        this.delegate = delegate;
    }
}

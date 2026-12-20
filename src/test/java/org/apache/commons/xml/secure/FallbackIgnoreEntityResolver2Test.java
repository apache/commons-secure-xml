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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLFilter;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;

class FallbackIgnoreEntityResolver2Test {

    private static final String USE_ENTITY_RESOLVER2 = "http://xml.org/sax/features/use-entity-resolver2";

    private static void assertResolverFeatureChanges(final XMLReader reader) throws Exception {
        // Saxon requires distinct document URIs when one filter transforms successive inputs.
        reader.setEntityResolver(identifyingResolver());
        reader.setFeature(USE_ENTITY_RESOLVER2, false);
        assertEquals("two", AttackTestSupport.captureCharacters(reader, documentWithExternalDtd("first.xml")));
        reader.setFeature(USE_ENTITY_RESOLVER2, true);
        assertEquals("four", AttackTestSupport.captureCharacters(reader, documentWithExternalDtd("doc.xml")));
    }

    private static InputSource documentWithExternalDtd(final String fileName) {
        final InputSource document = AttackTestSupport.inputSource("<!DOCTYPE root PUBLIC 'public' 'info.dtd'><root>&message;</root>");
        document.setSystemId("https://example.test/dir/" + fileName);
        return document;
    }

    /**
     * Each callback verifies the form of the system identifier and supplies a DTD that identifies the callback in the parsed text.
     * Override both methods because {@link DefaultHandler2} itself forwards the two-argument call to its four-argument method.
     *
     * @return a resolver that distinguishes the two SAX callbacks.
     */
    private static EntityResolver2 identifyingResolver() {
        return new DefaultHandler2() {
            @Override
            public InputSource resolveEntity(final String publicId, final String systemId) {
                assertEquals("public", publicId);
                assertEquals("https://example.test/dir/info.dtd", systemId);
                return AttackTestSupport.inputSource("<!ENTITY message 'two'>");
            }

            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId) {
                assertEquals("public", publicId);
                assertEquals("https://example.test/dir/doc.xml", baseURI);
                assertEquals("info.dtd", systemId);
                return AttackTestSupport.inputSource("<!ENTITY message 'four'>");
            }
        };
    }

    /**
     * Creates an identity filter with an explicit parent so the test can select the parent's resolver callback.
     *
     * @return the filter with its parent attached.
     * @throws Exception if filter or reader creation fails.
     */
    private static XMLFilter newFilter() throws Exception {
        final String stylesheet = AttackTestSupport.xsltBody("<xsl:copy-of select='.'/>");
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(stylesheet));
        filter.setParent(SecureSAXParserFactory.newNSXMLReader());
        return filter;
    }

    /**
     * Checks that a four-argument request supplies the same system identifier to a plain resolver and the empty fallback source.
     *
     * @param baseURI the base URI, or {@code null} if unavailable.
     * @param systemId the system identifier supplied by the parser.
     * @return the system identifier passed to the plain resolver.
     * @throws Exception if resolution fails.
     */
    private static String resolveWithDecliningResolver(final String baseURI, final String systemId) throws Exception {
        final List<String> requests = new ArrayList<>();
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2((publicId, id) -> {
            assertEquals("public", publicId);
            requests.add(id);
            return null;
        });
        final InputSource empty = floor.resolveEntity("name", "public", baseURI, systemId);
        final String resolved = empty.getSystemId();
        assertEquals(Collections.singletonList(resolved), requests);
        assertEquals("public", empty.getPublicId());
        assertEquals(-1, empty.getByteStream().read());
        return resolved;
    }

    /**
     * Checks that the empty fallback source carries the same system identifier passed to the plain resolver.
     *
     * <p>
     * <a href="https://www.w3.org/TR/xml/#sec-external-ent">XML 1.0, section 4.2.2</a> uses the location of the resource containing the entity declaration
     * as the base for relative references. Even when the resolver declines, the parser can use the system identifier of the empty source as a base URI.
     * </p>
     *
     * <p>
     * With a hierarchical base, {@link java.net.URI#resolve(java.net.URI)} can drop the document name for an empty or query-only reference and
     * collapse adjacent slashes. Check that the wrapper preserves empty path segments and removes dot segments only from the path, leaving
     * percent escapes, queries and fragments intact.
     * </p>
     *
     * <p>
     * Without a base URI, the wrapper must still escape spaces in absolute system identifiers and preserve existing escapes.
     * Direct calls also exercise malformed URIs and {@code #part} to check defensive handling. XML forbids fragments in system identifiers.
     * </p>
     *
     * @param baseURI The base URI of the resource containing the declaration, or {@code null} if unavailable.
     * @param systemId The system identifier supplied to the resolver.
     * @param expected The absolute identifier, or the original reference if resolution is impossible.
     * @throws Exception If the resolver fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @CsvSource({
        "jar:file:/lib/a.jar!/doc.xml, info.dtd, jar:file:/lib/a.jar!/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, ./info.dtd, jar:file:/lib/a.jar!/dir/info.dtd",
        "jar:file:/lib/a.jar!/dir//doc.xml, info.dtd, jar:file:/lib/a.jar!/dir//info.dtd",
        "jar:file:/lib/a.jar!/dir!/doc.xml, ../info.dtd, jar:file:/lib/a.jar!/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml?q=abc!/extra, info.dtd, jar:file:/lib/a.jar!/dir/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, sub//info.dtd, jar:file:/lib/a.jar!/dir/sub//info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, sub//../info.dtd, jar:file:/lib/a.jar!/dir/sub/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, sub//a/../info.dtd, jar:file:/lib/a.jar!/dir/sub//info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, sub/., jar:file:/lib/a.jar!/dir/sub/",
        "jar:file:/lib/a.jar!/dir/doc.xml, sub/../, jar:file:/lib/a.jar!/dir/",
        "jar:file:/lib/a.jar!/dir/doc.xml?v=1, '', jar:file:/lib/a.jar!/dir/doc.xml?v=1",
        "jar:file:/lib/a.jar!/dir/doc.xml?v=1, ?v=2, jar:file:/lib/a.jar!/dir/doc.xml?v=2",
        "jar:file:/lib/a.jar!/dir/doc.xml?v=1, #part, jar:file:/lib/a.jar!/dir/doc.xml?v=1#part",
        "jar:file:/lib/a.jar!/dir/doc.xml?q=a/b, ./info.dtd?q=x/../y, jar:file:/lib/a.jar!/dir/info.dtd?q=x/../y",
        "jar:file:/lib/a.jar!/dir/doc.xml, ../dtd/info.dtd, jar:file:/lib/a.jar!/dtd/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, ../../../info.dtd, jar:file:/lib/a.jar!/info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, ../.., jar:file:/lib/a.jar!/",
        "jar:file:/lib/a.jar!/doc.xml, ../..?v=2, jar:file:/lib/a.jar!/?v=2",
        "jar:file:/lib/a.jar!/dir/doc.xml, /info.dtd, jar:file:/lib/a.jar!/info.dtd",
        "JAR:file:/lib/a.jar!/dir/doc.xml, /x/../info.dtd, JAR:file:/lib/a.jar!/info.dtd",
        "jar:file:/my lib/a.jar!/my dir/doc.xml, my info.dtd, jar:file:/my%20lib/a.jar!/my%20dir/my%20info.dtd",
        "jar:https://example.test/a%20b.jar!/d%2Fr/doc.xml, a%20b c.dtd, jar:https://example.test/a%20b.jar!/d%2Fr/a%20b%20c.dtd",
        "jar:file:/lib/a.jar!/doc.xml, https://example.test/a b.dtd, https://example.test/a%20b.dtd",
        "jar:file:/lib/a.jar!/doc.xml, jar:file:/lib/b.jar!/info.dtd, jar:file:/lib/b.jar!/info.dtd",
        "file:/my dir/doc.xml, my info.dtd, file:/my%20dir/my%20info.dtd",
        "file:///my%20dir/doc.xml, a//info.dtd, file:///my%20dir/a//info.dtd",
        "file:/doc.xml, .//server/info.dtd, file:/.//server/info.dtd",
        "https://example.test/book/doc.xml?v=1, '', https://example.test/book/doc.xml?v=1",
        "https://example.test/book/doc.xml?v=1, ?v=2, https://example.test/book/doc.xml?v=2",
        "https://example.test/book/doc.xml?v=1, ?, https://example.test/book/doc.xml?",
        "https://example.test/book/doc.xml?v=1, a//info.dtd, https://example.test/book/a//info.dtd",
        "https://example.test/book/doc.xml?q=a/b#old, #new, https://example.test/book/doc.xml?q=a/b#new",
        "https://example.test/book/doc.xml?q=a/b#old, '', https://example.test/book/doc.xml?q=a/b",
        "https://example.test/book/doc.xml?v=1, ?q=a/../b#part, https://example.test/book/doc.xml?q=a/../b#part",
        "https://example.test/book//doc.xml, ./a/../info.dtd, https://example.test/book//info.dtd",
        "https://example.test/book/doc.xml, a//../info.dtd, https://example.test/book/a/info.dtd",
        "https://example.test/book/doc.xml, ../../../info.dtd, https://example.test/info.dtd",
        "https://example.test/book/doc.xml, /a//b/.., https://example.test/a//",
        "https://example.test/%2F/doc.xml, %2e%2e/a%20b.dtd, https://example.test/%2F/%2e%2e/a%20b.dtd",
        "https://example.test, info.dtd, https://example.test/info.dtd",
        "https://example.test?v=1, ?v=2, https://example.test?v=2",
        "https://example.test/book/doc.xml?v=1, //other.test?q=2, https://other.test?q=2",
        "https://example.test/book/doc.xml, //other.test:8443/a/../b//info.dtd, https://other.test:8443/b//info.dtd",
        "https://user%40name@[::1]:8443/a/doc.xml, b//info.dtd, https://user%40name@[::1]:8443/a/b//info.dtd",
        "https://example.test/dir/doc.xml, ../a%20b c.dtd, https://example.test/a%20b%20c.dtd",
        "jar:file:/lib/a.jar, info.dtd, info.dtd",
        "jar:relative.jar!/dir/doc.xml, info.dtd, info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, bad%XX.dtd, bad%XX.dtd",
        "file:/bad%XX/doc.xml, info.dtd, info.dtd",
        "urn:example:document, info.dtd, info.dtd",
        ", file:/my info.dtd, file:/my%20info.dtd",
        ", jar:file:/my%20lib.jar!/a b/doc.dtd, jar:file:/my%20lib.jar!/a%20b/doc.dtd",
        ", bad%XX.dtd, bad%XX.dtd",
        ",,"
    })
    void absolutizesSystemIdsForPlainResolversAndFallback(final String baseURI, final String systemId, final String expected) throws Exception {
        assertEquals(expected, resolveWithDecliningResolver(baseURI, systemId));
    }

    /**
     * Checks that resolution avoids the working directory when the location is already absolute or no usable reference is available.
     * A schema resolver may supply an in-memory DTD with an absolute location even when the application cannot read its working directory.
     *
     * @param baseURI the base URI supplied by the resolver.
     * @param systemId the system identifier supplied by the resolver.
     * @param expected the resolved identifier, or {@code null} if resolution is impossible.
     */
    @ParameterizedTest
    @Tag("sax")
    @CsvSource({
        ", https://example.test/names.dtd, https://example.test/names.dtd",
        "https://example.test/dtd/, names.dtd, https://example.test/dtd/names.dtd",
        "jar:file:/lib/a.jar!/dtd/, names.dtd, jar:file:/lib/a.jar!/dtd/names.dtd",
        "urn:example:document, names.dtd,",
        ", bad%XX.dtd,",
        ",,"
    })
    void avoidsUnnecessaryDefaultBaseLookup(final String baseURI, final String systemId, final String expected) {
        assertEquals(expected, FallbackIgnoreEntityResolver2.absoluteSystemId(baseURI, systemId, () -> fail("Unexpected working directory lookup")));
    }

    /**
     * Checks that a DOM builder honors the factory's {@code use-entity-resolver2} setting even when the caller implements both callbacks.
     *
     * @param enabled whether the parser should use the four-argument callback.
     * @throws Exception if configuration or parsing fails.
     */
    @ParameterizedTest
    @Tag("dom")
    @ValueSource(booleans = {false, true})
    void followsDomResolverFeature(final boolean enabled) throws Exception {
        assumeTrue(AttackTestSupport.DOM_RESOLVES_INTERNAL_ENTITIES, "platform DOM does not resolve user-defined entities");
        final DocumentBuilderFactory factory = SecureDocumentBuilderFactory.newInstance();
        factory.setFeature(USE_ENTITY_RESOLVER2, enabled);
        final DocumentBuilder builder = AttackTestSupport.strictDocumentBuilder(factory);
        builder.setEntityResolver(identifyingResolver());
        assertEquals(enabled ? "four" : "two", builder.parse(documentWithExternalDtd("doc.xml")).getDocumentElement().getTextContent());
    }

    /**
     * Checks that a filter forwards the parent's choice of resolver callback. A filter that implements only {@link EntityResolver} loses the
     * separate base URI and relative system ID even when the parent supports {@link EntityResolver2}.
     *
     * @throws Exception if configuration, parsing or transformation fails.
     */
    @Test
    @Tag("trax")
    void followsFilterResolverFeatureChanges() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        assertResolverFeatureChanges(newFilter());
    }

    /**
     * Checks that the same SAX reader and resolver switch callbacks when {@code use-entity-resolver2} changes between parses.
     *
     * @throws Exception if configuration or parsing fails.
     */
    @Test
    @Tag("sax")
    void followsSaxResolverFeatureChanges() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        assertResolverFeatureChanges(SecureSAXParserFactory.newNSXMLReader());
    }

    @Test
    void forwardsGetExternalSubsetOnlyToExtendedDelegates() throws Exception {
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(null);
        assertNull(floor.getExternalSubset("name", "https://example.test/base/"));
        floor.setDelegate((publicId, systemId) -> new InputSource());
        assertNull(floor.getExternalSubset("name", "https://example.test/base/"));
        final InputSource expected = new InputSource();
        floor.setDelegate(new DefaultHandler2() {

            @Override
            public InputSource getExternalSubset(final String name, final String baseURI) {
                return expected;
            }
        });
        assertSame(expected, floor.getExternalSubset("name", "https://example.test/base/"));
    }

    /**
     * Checks that denied access to {@code user.dir} leaves the absolute identifier unavailable.
     *
     * <p>
     * A plain resolver can still supply the DTD from memory using the original identifier. Letting the lookup exception escape would
     * prevent the parser from reaching the resolver or the empty fallback.
     * </p>
     */
    @Test
    @Tag("sax")
    void handlesDeniedWorkingDirectoryAccess() {
        assertNull(FallbackIgnoreEntityResolver2.absoluteSystemId(null, "test file.dtd", () -> {
            throw new SecurityException("Cannot read user.dir");
        }));
    }

    /**
     * Checks that an extended resolver controls the mapping from a literal reference to an input source.
     *
     * <p>
     * {@link EntityResolver2#resolveEntity(String, String, String, String)} accepts a relative system identifier and a separate base URI. The wrapper must
     * pass both through so the caller can match {@code ../my info.dtd} as written and supply its own system identifier for nested references.
     * Even when both name and base URI are absent, the parser still selected the four-argument callback.
     * </p>
     *
     * @param entityName the entity name, or {@code null} if unavailable.
     * @param baseURI the base URI, or {@code null} if unavailable.
     * @throws Exception If the resolver fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @CsvSource({"name, jar:file:/lib/a.jar!/dir/doc.xml", "name, catalog/doc.xml", "name, ''", ","})
    void preservesExtendedResolverArgumentsAndResult(final String entityName, final String baseURI) throws Exception {
        final InputSource supplied = new InputSource("file:/mapped.dtd");
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(new DefaultHandler2() {
            @Override
            public InputSource resolveEntity(final String publicId, final String systemId) {
                return fail("The parser selected the four-argument callback");
            }

            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String base, final String systemId) {
                assertEquals(entityName, name);
                assertEquals("public", publicId);
                assertEquals(baseURI, base);
                assertEquals("../my info.dtd", systemId);
                return supplied;
            }
        });
        assertSame(supplied, floor.resolveEntity(entityName, "public", baseURI, "../my info.dtd"));
        assertEquals("file:/mapped.dtd", supplied.getSystemId());
    }

    /**
     * Checks that a two-argument request stays on that callback even for an {@link EntityResolver2}. If the caller declines, the floor must
     * supply empty content without retrying the four-argument callback.
     *
     * @param resolve whether the caller supplies an input source.
     * @throws Exception if resolution fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @ValueSource(booleans = {false, true})
    void preservesTwoArgumentCallback(final boolean resolve) throws Exception {
        final InputSource supplied = new InputSource("file:/mapped.dtd");
        final List<String> requests = new ArrayList<>();
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(new DefaultHandler2() {
            @Override
            public InputSource resolveEntity(final String publicId, final String systemId) {
                assertEquals("public", publicId);
                requests.add(systemId);
                return resolve ? supplied : null;
            }

            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId) {
                return fail("The parser selected the two-argument callback");
            }
        });
        final InputSource result = floor.resolveEntity("public", "file:/info.dtd");
        assertEquals(Collections.singletonList("file:/info.dtd"), requests);
        if (resolve) {
            assertSame(supplied, result);
        } else {
            assertEquals("public", result.getPublicId());
            assertEquals("file:/info.dtd", result.getSystemId());
            assertEquals(-1, result.getByteStream().read());
        }
    }

    /**
     * Checks that a two-argument request preserves relative identifiers and escapes spaces in absolute ones.
     *
     * <p>
     * The JDK can pass a literal such as {@code parts/inner names.ent} for a parameter entity declared in an external DTD.
     * This callback has no base URI argument, so resolving against the working directory could identify an unrelated local file.
     * </p>
     *
     * @param systemId the identifier supplied by the parser.
     * @param expected the identifier passed to the plain resolver and used for the empty fallback.
     * @throws Exception if resolution fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @CsvSource({
        "parts/inner names.ent, parts/inner names.ent",
        "parts/names.ent, parts/names.ent",
        "file:/my info.dtd, file:/my%20info.dtd",
        "jar:file:/my%20lib.jar!/a b/doc.dtd, jar:file:/my%20lib.jar!/a%20b/doc.dtd",
        "bad%XX.dtd, bad%XX.dtd",
        ","
    })
    void preservesTwoArgumentSystemId(final String systemId, final String expected) throws Exception {
        final List<String> requests = new ArrayList<>();
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2((publicId, id) -> {
            requests.add(id);
            return null;
        });
        assertEquals(expected, floor.resolveEntity("public", systemId).getSystemId());
        assertEquals(Collections.singletonList(expected), requests);
    }

    /**
     * Checks that a plain resolver receives an absolute file URI when a four-argument request lacks an absolute base URI.
     *
     * <p>
     * {@link EntityResolver2} specifies an absolute or {@code null} base URI. The {@code null} case checks compatibility with the JDK parser and
     * Apache Xerces for a stream without a system identifier. The empty and relative cases check defensive handling of bases outside that contract.
     * Compare paths to allow equivalent spellings such as {@code file:/} and {@code file:///} without consulting the file system for the DTD.
     * </p>
     *
     * @param baseURI the missing, empty or relative document location.
     * @param systemId the entity reference, which may already contain escapes.
     * @param expectedPath the resulting file path relative to the working directory.
     * @throws Exception if resolution fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @CsvSource({
        ", my info.dtd, my info.dtd",
        "'', my%20info.dtd, my info.dtd",
        "catalog/, info.dtd, catalog/info.dtd",
        "my docs/doc.xml, sub/../my%20info.dtd, my docs/my info.dtd",
        "catalog/doc.xml, ../my info.dtd, my info.dtd"
    })
    void resolvesAgainstWorkingDirectory(final String baseURI, final String systemId, final String expectedPath) throws Exception {
        final String resolved = resolveWithDecliningResolver(baseURI, systemId);
        assertEquals(Paths.get(expectedPath).toAbsolutePath(), Paths.get(URI.create(resolved)));
    }

    /**
     * Checks that a working directory URI without a trailing slash retains its last path segment.
     * {@link java.nio.file.Path#toUri()} can omit the slash when the directory is unavailable.
     */
    @Test
    @Tag("sax")
    void resolvesAgainstWorkingDirectoryWithoutTrailingSlash() {
        assertEquals("file:///work/my%20project/info.dtd",
                FallbackIgnoreEntityResolver2.absoluteSystemId(null, "info.dtd", () -> URI.create("file:///work/my%20project")));
    }

    @Test
    void resolvesDelegatesAndAllFallbackPaths() throws Exception {
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(null);
        assertEquals("https://example.test/base/entity.dtd", floor.resolveEntity("name", "public", "https://example.test/base/", "entity.dtd").getSystemId());
        final InputSource empty = floor.resolveEntity("name", "public", "my docs/doc.xml", "entity.dtd");
        assertEquals(Paths.get("my docs", "entity.dtd").toAbsolutePath(), Paths.get(URI.create(empty.getSystemId())));
        assertNotNull(floor.resolveEntity("public", null));
        final InputSource expected = new InputSource();
        final EntityResolver plain = (publicId, systemId) -> expected;
        floor.setDelegate(plain);
        assertSame(expected, floor.resolveEntity("name", "public", "https://example.test/base/", "entity.dtd"));
        final EntityResolver2 extended = new DefaultHandler2() {

            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String base, final String system) {
                return expected;
            }
        };
        floor.setDelegate(extended);
        assertSame(expected, floor.resolveEntity("name", "public", "base", "system"));
        floor.setDelegate(null);
        System.setProperty(SecureException.THROW_ON_UNRESOLVED, "true");
        try {
            assertThrows(SAXException.class, () -> floor.resolveEntity("p", "s"));
        } finally {
            System.clearProperty(SecureException.THROW_ON_UNRESOLVED);
        }
    }

    /**
     * Checks that a plain resolver on a filter receives the same DTD location with either parent callback.
     *
     * <p>
     * With the feature disabled, the parser expands the system identifier. With it enabled, the filter receives the literal and a {@code null} base URI,
     * so the filter must expand the identifier before forwarding the request. The input has no system ID in either case.
     * </p>
     *
     * @param enabled whether the parent should call the four-argument resolver.
     * @throws Exception if filter creation, parsing or transformation fails.
     */
    @ParameterizedTest
    @Tag("trax")
    @ValueSource(booleans = {false, true})
    void resolvesFilterDtdWithoutDocumentSystemId(final boolean enabled) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        final XMLFilter filter = newFilter();
        filter.setFeature(USE_ENTITY_RESOLVER2, enabled);
        filter.setEntityResolver((publicId, systemId) -> {
            assertEquals(Paths.get("test file.dtd").toAbsolutePath(), Paths.get(URI.create(systemId)));
            return AttackTestSupport.inputSource("<!ENTITY message 'resolved'>");
        });
        final InputSource input = AttackTestSupport.inputSource("<!DOCTYPE root SYSTEM 'test file.dtd'><root>&message;</root>");
        assertEquals("resolved", AttackTestSupport.captureCharacters(filter, input));
    }

    /**
     * Checks that a nested parameter entity stays relative to its declaring DTD with either SAX callback.
     *
     * <p>
     * With {@code use-entity-resolver2} disabled, the JDK can report the literal while Apache Xerces supplies the absolute URL.
     * A resolver that knows the DTD location can handle either form unless the wrapper has already changed the literal into a local file URL.
     * </p>
     *
     * @param enabled whether to use the four-argument callback.
     * @throws Exception if configuration or parsing fails.
     */
    @ParameterizedTest
    @Tag("sax")
    @ValueSource(booleans = {false, true})
    void resolvesNestedParameterEntity(final boolean enabled) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        final XMLReader reader = SecureSAXParserFactory.newNSXMLReader();
        reader.setFeature(USE_ENTITY_RESOLVER2, enabled);
        final String dtd = "https://example.test/forms/sample.dtd";
        final String nested = "https://example.test/forms/parts/inner%20names.ent";
        reader.setEntityResolver((publicId, systemId) -> {
            if (dtd.equals(systemId)) {
                final InputSource source = AttackTestSupport.inputSource("<!ENTITY % names SYSTEM 'parts/inner names.ent'>%names;");
                source.setSystemId(dtd);
                return source;
            }
            assertEquals(nested, enabled ? systemId : URI.create(dtd).resolve(systemId.replace(" ", "%20")).toString());
            return AttackTestSupport.inputSource("<!ENTITY message 'resolved'>");
        });
        final InputSource input = AttackTestSupport.inputSource("<!DOCTYPE root SYSTEM '" + dtd + "'><root>&message;</root>");
        assertEquals("resolved", AttackTestSupport.captureCharacters(reader, input));
    }
}

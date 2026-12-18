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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;

class FallbackIgnoreEntityResolver2Test {

    /**
     * Checks that the empty fallback source carries the same system identifier passed to the plain resolver.
     *
     * <p>
     * <a href="https://www.w3.org/TR/xml/#sec-external-ent">XML 1.0, section 4.2.2</a> uses the location of the resource containing the entity declaration
     * as the base for relative references. Even when the resolver declines, the parser can use the system identifier of the empty source as a base URI.
     * </p>
     *
     * <p>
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
        "https://example.test/dir/doc.xml, ../a%20b c.dtd, https://example.test/a%20b%20c.dtd",
        "jar:file:/lib/a.jar, info.dtd, info.dtd",
        "jar:relative.jar!/dir/doc.xml, info.dtd, info.dtd",
        "jar:file:/lib/a.jar!/dir/doc.xml, bad%XX.dtd, bad%XX.dtd",
        "file:/bad%XX/doc.xml, info.dtd, info.dtd",
        "urn:example:document, info.dtd, info.dtd",
        ", file:/my info.dtd, file:/my%20info.dtd",
        ", my info.dtd, my info.dtd"
    })
    void absolutizesSystemIdsForPlainResolversAndFallback(final String baseURI, final String systemId, final String expected) throws Exception {
        final List<String> requests = new ArrayList<>();
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2((publicId, id) -> {
            requests.add(id);
            return null;
        });
        final InputSource empty = floor.resolveEntity("name", "public", baseURI, systemId);
        assertEquals(Collections.singletonList(expected), requests);
        assertEquals(expected, empty.getSystemId());
        assertEquals("public", empty.getPublicId());
        assertEquals(-1, empty.getByteStream().read());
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
     * Checks that an extended resolver controls the mapping from a literal reference to an input source.
     *
     * <p>
     * {@link EntityResolver2#resolveEntity(String, String, String, String)} accepts a relative system identifier and a separate base URI. The wrapper must
     * pass both through so the caller can match {@code ../my info.dtd} as written and supply its own system identifier for nested references.
     * </p>
     *
     * @throws Exception If the resolver fails.
     */
    @Test
    @Tag("sax")
    void preservesExtendedResolverArgumentsAndResult() throws Exception {
        final String baseURI = "jar:file:/lib/a.jar!/dir/doc.xml";
        final InputSource supplied = new InputSource("file:/mapped.dtd");
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(new DefaultHandler2() {
            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String base, final String systemId) {
                assertEquals("name", name);
                assertEquals("public", publicId);
                assertEquals(baseURI, base);
                assertEquals("../my info.dtd", systemId);
                return supplied;
            }
        });
        assertSame(supplied, floor.resolveEntity("name", "public", baseURI, "../my info.dtd"));
        assertEquals("file:/mapped.dtd", supplied.getSystemId());
    }

    @Test
    void resolvesDelegatesAndAllFallbackPaths() throws Exception {
        final FallbackIgnoreEntityResolver2 floor = new FallbackIgnoreEntityResolver2(null);
        assertEquals("https://example.test/base/entity.dtd", floor.resolveEntity("name", "public", "https://example.test/base/", "entity.dtd").getSystemId());
        assertEquals("entity.dtd", floor.resolveEntity("name", "public", "not a URI/doc.xml", "entity.dtd").getSystemId());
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
}

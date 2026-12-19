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

import static org.apache.commons.xml.secure.AttackTestSupport.inputSource;
import static org.apache.commons.xml.secure.AttackTestSupport.streamSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.transform.Source;
import javax.xml.transform.sax.SAXSource;
import javax.xml.validation.SchemaFactory;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.bootstrap.DOMImplementationRegistry;
import org.w3c.dom.ls.DOMImplementationLS;
import org.w3c.dom.ls.LSInput;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

/**
 * Tests DTD resolution while the secure reader parses an XML schema. The schema loader handles imports and includes, but the reader
 * needs access to the factory's resource resolver before the loader can see the schema's element declarations.
 */
@Tag("schema")
class SchemaDtdResolverTest {

    private enum Content {
        BYTES, CHARACTERS, STRING
    }

    private static final String SCHEMA_ID = "https://example.test/schemas/main.xsd";
    private static final String XSD = "<!DOCTYPE xs:schema PUBLIC 'schema declarations' 'names.dtd'>"
            + "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='&element;' type='xs:string'/></xs:schema>";
    private static final String DTD = "<!ENTITY element 'caf\u00e9'>";

    private static SchemaFactory factory() {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        return SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
    }

    private static LSInput newInput() throws Exception {
        final DOMImplementationLS ls = (DOMImplementationLS) DOMImplementationRegistry.newInstance().getDOMImplementation("LS");
        return ls.createLSInput();
    }

    /**
     * Checks that the adapter declines an answer without a usable identifier or content. A relative redirect with an opaque or malformed
     * base would otherwise let SAX open a same-named file beside the schema. An explicit empty reader still supplies valid content.
     *
     * @param baseURI the base URI returned by the resolver.
     * @param systemId the absent, empty or unresolvable system identifier.
     * @throws Exception if input construction or resolution fails.
     */
    @ParameterizedTest
    @CsvSource({"https://example.test/,", "https://example.test/, ''", "urn:example:catalog, mapped.dtd", "bad%XX, mapped.dtd",
        "https://example.test/, bad%XX"})
    void declinesUnusableRedirects(final String baseURI, final String systemId) throws Exception {
        final LSInput input = newInput();
        input.setBaseURI(baseURI);
        input.setPublicId("public");
        input.setSystemId(systemId);
        input.setStringData("");
        final SchemaEntityResolver resolver = new SchemaEntityResolver((type, namespace, id, system, base) -> input);
        assertNull(resolver.resolveEntity("name", "public", SCHEMA_ID, "names.dtd"));
        final StringReader empty = new StringReader("");
        input.setCharacterStream(empty);
        final InputSource resolved = resolver.resolveEntity("name", "public", SCHEMA_ID, "names.dtd");
        assertSame(empty, resolved.getCharacterStream());
        assertNull(resolved.getSystemId());
    }

    /**
     * Checks that a caller's reader retains its own entity resolver even when the factory has a resource resolver.
     *
     * @throws Exception if compilation or validation fails.
     */
    @Test
    void keepsCallerSuppliedReaderResolver() throws Exception {
        final SchemaFactory factory = factory();
        factory.setResourceResolver((type, namespace, publicId, systemId, base) -> fail("The caller's XMLReader owns DTD resolution"));
        final XMLReader reader = SecureSAXParserFactory.newNSXMLReader();
        final EntityResolver resolver = (publicId, systemId) -> inputSource(DTD);
        reader.setEntityResolver(resolver);
        final SAXSource source = new SAXSource(reader, inputSource(XSD));
        source.setSystemId(SCHEMA_ID);
        factory.newSchema(source).newValidator().validate(streamSource("<caf\u00e9/>"));
        assertSame(resolver, reader.getEntityResolver());
    }

    /**
     * An unused DTD can resolve to empty content without affecting compilation. Strict mode must reject the same lookup, even after
     * the caller clears the factory resolver. A URN makes an accidental attempt to open the DTD fail locally.
     *
     * @param clear whether to clear the declining resolver before compilation.
     * @throws Exception if compilation with empty content fails.
     */
    @ParameterizedTest
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    @ValueSource(booleans = {false, true})
    void preservesUnresolvedDtdPolicy(final boolean clear) throws Exception {
        final String xsd = "<!DOCTYPE xs:schema SYSTEM 'urn:test:unused'><xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'/>";
        final SchemaFactory factory = factory();
        final List<String> requests = new ArrayList<>();
        factory.setResourceResolver((type, namespace, publicId, systemId, base) -> {
            requests.add(systemId);
            return null;
        });
        if (clear) {
            factory.setResourceResolver(null);
        }
        final List<String> expected = clear ? Collections.emptyList() : Collections.singletonList("urn:test:unused");
        final String key = SecureException.THROW_ON_UNRESOLVED;
        final String saved = System.clearProperty(key);
        try {
            factory.newSchema(streamSource(xsd));
            assertEquals(expected, requests);
            requests.clear();
            System.setProperty(key, "true");
            final SAXException failure = assertThrows(SAXException.class, () -> factory.newSchema(streamSource(xsd)));
            assertTrue(failure.getMessage().contains(key));
            assertEquals(expected, requests);
        } finally {
            if (saved == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, saved);
            }
        }
    }

    /**
     * Checks that a runtime exception from the resource resolver reaches the caller of {@code newSchema} unchanged.
     */
    @Test
    void propagatesResolverFailure() {
        final SchemaFactory factory = factory();
        final IllegalStateException failure = new IllegalStateException("resolver failed");
        factory.setResourceResolver((type, namespace, publicId, systemId, base) -> {
            throw failure;
        });
        assertSame(failure, assertThrows(IllegalStateException.class, () -> factory.newSchema(streamSource(XSD))));
    }

    /**
     * Checks that a relative redirect without an absolute base uses the working directory, as it does when the JDK and Apache Xerces compile a stream
     * directly. Passing the relative ID through to SAX would resolve it against the schema's location instead.
     *
     * @param baseURI the missing, empty or relative base URI of the resolver's answer.
     * @throws Exception if the LS input cannot be created.
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "catalog/")
    void resolvesRelativeRedirectInWorkingDirectory(final String baseURI) throws Exception {
        final LSInput input = newInput();
        input.setBaseURI(baseURI);
        input.setSystemId("mapped names.dtd");
        final SchemaEntityResolver resolver = new SchemaEntityResolver((type, namespace, id, system, base) -> input);
        final InputSource source = resolver.resolveEntity("name", null, SCHEMA_ID, "names.dtd");
        assertEquals(Paths.get(baseURI == null ? "" : baseURI, "mapped names.dtd").toUri(), URI.create(source.getSystemId()));
    }

    /**
     * Checks that a DTD supplied in memory or by an identifier-only redirect can refer to a second resource. Its mapped location
     * supplies the base for the nested reference, even when the schema itself is in a different directory.
     *
     * @param redirect whether the parser should open the mapped DTD itself.
     * @param directory the local directory for the mapped DTD.
     * @throws Exception if mapping, compilation or validation fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resolvesNestedEntitiesAgainstMappedDtd(final boolean redirect, @TempDir final Path directory) throws Exception {
        final SchemaFactory factory = factory();
        final String declarations = "<!ENTITY % nested SYSTEM 'elements.ent'>%nested;";
        final Path mapped = directory.resolve("mapped names.dtd");
        final LSInput dtd = newInput();
        dtd.setBaseURI(directory.toUri().toString());
        dtd.setSystemId(mapped.getFileName().toString());
        if (redirect) {
            Files.write(mapped, declarations.getBytes(StandardCharsets.UTF_8));
            dtd.setStringData("");
        } else {
            dtd.setStringData(declarations);
        }
        final LSInput nested = newInput();
        nested.setStringData(DTD);
        factory.setResourceResolver((type, namespace, publicId, systemId, base) -> {
            assertEquals(XMLConstants.XML_DTD_NS_URI, type);
            if ("names.dtd".equals(systemId)) {
                return dtd;
            }
            assertEquals("elements.ent", systemId);
            assertEquals(mapped.toUri(), URI.create(base));
            return nested;
        });
        factory.newSchema(streamSource(XSD)).newValidator().validate(streamSource("<caf\u00e9/>"));
    }

    /**
     * Checks that both kinds of source for which the library creates a reader consult the factory resolver for the document's DTD.
     * The DTD supplies the element name, so validation also checks that the reader consumed the answer and honored the byte stream encoding.
     *
     * @param sax whether to use a readerless SAX source instead of a stream source.
     * @param content how the resolver supplies the DTD.
     * @throws Exception if creating the input, compiling the schema or validating the document fails.
     */
    @ParameterizedTest
    @CsvSource({"false, BYTES", "false, CHARACTERS", "false, STRING", "true, BYTES", "true, CHARACTERS", "true, STRING"})
    void resolvesSchemaDtd(final boolean sax, final Content content) throws Exception {
        final SchemaFactory factory = factory();
        final LSInput input = newInput();
        input.setStringData("invalid if a stream is present");
        if (content == Content.BYTES) {
            input.setByteStream(new ByteArrayInputStream(DTD.getBytes(StandardCharsets.ISO_8859_1)));
            input.setEncoding(StandardCharsets.ISO_8859_1.name());
        } else if (content == Content.CHARACTERS) {
            input.setByteStream(new ByteArrayInputStream(new byte[0]));
            input.setCharacterStream(new StringReader(DTD));
        } else {
            input.setStringData(DTD);
        }
        factory.setResourceResolver((type, namespace, publicId, systemId, base) -> {
            assertEquals(XMLConstants.XML_DTD_NS_URI, type);
            assertNull(namespace);
            assertEquals("schema declarations", publicId);
            assertEquals("names.dtd", systemId);
            assertEquals(SCHEMA_ID, base);
            return input;
        });
        final Source source = sax ? new SAXSource(inputSource(XSD)) : streamSource(XSD);
        source.setSystemId(SCHEMA_ID);
        factory.newSchema(source).newValidator().validate(streamSource("<caf\u00e9/>"));
        if (sax) {
            assertNull(((SAXSource) source).getXMLReader());
        }
    }

    /**
     * A reader using SAX's original two-argument callback supplies no base URI. The resolver can still return its own public and system IDs.
     *
     * @throws Exception if input construction or resolution fails.
     */
    @Test
    void supportsTwoArgumentCallback() throws Exception {
        final LSInput input = newInput();
        input.setPublicId("mapped");
        input.setSystemId("file:/mapped.dtd");
        final EntityResolver resolver = new SchemaEntityResolver((type, namespace, publicId, systemId, base) -> {
            assertEquals(XMLConstants.XML_DTD_NS_URI, type);
            assertNull(namespace);
            assertEquals("public", publicId);
            assertEquals("file:/original.dtd", systemId);
            assertNull(base);
            return input;
        });
        final InputSource source = resolver.resolveEntity("public", "file:/original.dtd");
        assertEquals("mapped", source.getPublicId());
        assertEquals("file:/mapped.dtd", source.getSystemId());
    }
}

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;

@Tag("trax")
class SecureTransformerTest {

    private static String transform(final Transformer transformer, final StreamSource source) throws TransformerException {
        final StringWriter output = new StringWriter();
        transformer.transform(source, new StreamResult(output));
        return output.toString();
    }

    /**
     * A transformer a caller configured before this library saw it, the shape a caller's own Templates hands out.
     */
    private static SecureTransformer wrap(final URIResolver carried) throws Exception {
        final Transformer delegate = TransformerFactory.newInstance().newTransformer(AttackTestSupport.resourceSource("with-document.xsl"));
        delegate.setURIResolver(carried);
        return new SecureTransformer(delegate, null, null, false);
    }

    @Test
    void adoptsAResolverTheDelegateAlreadyCarries() throws Exception {
        final URIResolver carried = (href, base) -> new StreamSource(new StringReader("<opted-in/>"));
        final SecureTransformer transformer = wrap(carried);
        assertSame(carried, transformer.getURIResolver(), "the resolver the delegate carried must survive the wrapping");
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(output));
        assertTrue(output.toString().contains("opted-in"), "the carried resolver must answer document()");
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER), "the real resource must not be fetched");
    }

    @Test
    void carriesTheAdoptedResolverThroughReset() throws Exception {
        final URIResolver carried = (href, base) -> new StreamSource(new StringReader("<opted-in/>"));
        final SecureTransformer transformer = wrap(carried);
        // reset() re-seeds the floor, and the seed is the resolver the delegate carried, not the factory's.
        transformer.reset();
        assertSame(carried, transformer.getURIResolver(), "reset must restore the resolver the delegate carried");
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(output));
        assertTrue(output.toString().contains("opted-in"), "the carried resolver must still answer document() after a reset");
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER), "the real resource must not be fetched");
    }

    @Test
    void forwardsEveryTransformerMethod() throws Exception {
        final TransformerFactory factory = TransformerFactory.newInstance();
        final SecureTransformer transformer = new SecureTransformer(factory
                .newTemplates(new StreamSource(new StringReader(
                        "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:template match='/'/></xsl:stylesheet>")))
                .newTransformer(), null, null, false);
        transformer.clearParameters();
        transformer.setParameter("p", "v");
        assertNotNull(transformer.getParameter("p"));
        transformer.setOutputProperty(OutputKeys.METHOD, "xml");
        assertNotNull(transformer.getOutputProperty(OutputKeys.METHOD));
        transformer.setOutputProperties(new Properties());
        assertNotNull(transformer.getOutputProperties());
        transformer.setErrorListener(new ErrorListener() {

            @Override
            public void error(final TransformerException e) {
            }

            @Override
            public void fatalError(final TransformerException e) {
            }

            @Override
            public void warning(final TransformerException e) {
            }
        });
        assertNotNull(transformer.getErrorListener());
        transformer.setURIResolver((href, base) -> null);
        assertNotNull(transformer.getURIResolver());
        transformer.transform(new DOMSource(DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()), new StreamResult(new StringWriter()));
        transformer.reset();
    }

    @Test
    void keepsTheFloorUnderACarriedResolverThatDeclines() throws Exception {
        // Adopting the caller's resolver must not make the floor reachable around: what the resolver declines stays unfetched.
        final SecureTransformer transformer = wrap((href, base) -> null);
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(output));
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER), "document() the resolver declined must not be fetched");
    }

    /**
     * Checks that a lazy source opens its input only once. Checking for an empty source and then requesting the input again to build the SAX source
     * could leak the first stream or reader.
     *
     * @param bytes whether the source supplies a byte stream or a character reader.
     * @throws TransformerException if the identity transformation fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void opensStreamSourceOnce(final boolean bytes) throws TransformerException {
        final StreamSource source = new StreamSource() {
            private boolean opened;

            @Override
            public InputStream getInputStream() {
                if (!bytes) {
                    return null;
                }
                assertFalse(opened, "Requested a second byte stream");
                opened = true;
                return new ByteArrayInputStream("<root>value</root>".getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public Reader getReader() {
                if (bytes) {
                    return null;
                }
                assertFalse(opened, "Requested a second reader");
                opened = true;
                return new StringReader("<root>value</root>");
            }
        };
        assertTrue(transform(SecureTransformerFactory.newInstance().newTransformer(), source).contains("<root>value</root>"));
    }

    /**
     * Checks that the transformer reads from the caller's current position. Probing for an empty source with {@code StreamSource.isEmpty()}
     * can reset the input and expose the non-XML prefix that the caller already consumed.
     *
     * @param bytes whether to supply a byte stream or a character reader.
     * @throws Exception if reading the prefix or transforming the document fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesStreamSourcePosition(final boolean bytes) throws Exception {
        final String input = "!<root>value</root>";
        final StreamSource source;
        if (bytes) {
            final ByteArrayInputStream stream = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
            assertEquals('!', stream.read());
            source = new StreamSource(stream);
        } else {
            final StringReader reader = new StringReader(input);
            assertEquals('!', reader.read());
            source = new StreamSource(reader);
        }
        assertTrue(transform(SecureTransformerFactory.newInstance().newTransformer(), source).contains("<root>value</root>"));
    }

    /**
     * Checks that a system ID alone still identifies an input document, even when the caller supplies neither a byte stream nor a reader.
     *
     * @param directory the directory for the input file.
     * @throws Exception if writing or transforming the document fails.
     */
    @Test
    void readsStreamSourceWithOnlySystemId(@TempDir final Path directory) throws Exception {
        final Path input = Files.write(directory.resolve("input.xml"), "<root>value</root>".getBytes(StandardCharsets.UTF_8));
        assertTrue(transform(SecureTransformerFactory.newInstance().newTransformer(), new StreamSource(input.toFile())).contains("<root>value</root>"));
    }

    /**
     * Checks that the identity transformer creates a document with no children for an empty stream source.
     *
     * @throws TransformerException if the transformation fails.
     */
    @Test
    void transformsEmptyStreamSourceByIdentity() throws TransformerException {
        final DOMResult result = new DOMResult();
        SecureTransformerFactory.newInstance().newTransformer().transform(new StreamSource(), result);
        assertNull(assertInstanceOf(Document.class, result.getNode()).getFirstChild());
    }

    /**
     * Checks that the stylesheet runs on the empty document and sees no document element. A SAX source with no input caused the JDK to throw
     * and Xalan to write nothing. Reusing the transformer checks that the empty document applies only to the current call.
     *
     * @param templates whether to create the transformer from compiled templates or directly from the stylesheet.
     * @throws TransformerException if compilation or transformation fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transformsEmptyStreamSourceWithStylesheet(final boolean templates) throws TransformerException {
        final TransformerFactory factory = SecureTransformerFactory.newInstance();
        final StreamSource stylesheet = AttackTestSupport.streamSource(AttackTestSupport.xsltBody("<xsl:value-of select='count(/*)'/>"));
        final Transformer transformer = templates ? factory.newTemplates(stylesheet).newTransformer() : factory.newTransformer(stylesheet);
        transformer.setOutputProperty(OutputKeys.METHOD, "text");
        assertEquals("0", transform(transformer, new StreamSource()));
        assertEquals("1", transform(transformer, new StreamSource(new StringReader("<root/>"))));
        assertEquals("0", transform(transformer, new StreamSource()));
    }
}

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import javax.xml.transform.TransformerConfigurationException;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLFilter;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * Tests how filters from {@link SecureTransformerFactory} dispatch lexical events in the transformed output.
 */
@Tag("trax")
class XMLFilterLexicalHandlerTest {

    /**
     * Records both kinds of events so a test can detect callbacks sent to the wrong handler or delivered twice.
     */
    private static final class RecordingHandler extends DefaultHandler2 {

        private final List<String> comments = new ArrayList<>();
        private final StringBuilder text = new StringBuilder();

        @Override
        public void characters(final char[] ch, final int start, final int length) {
            text.append(ch, start, length);
        }

        @Override
        public void comment(final char[] ch, final int start, final int length) {
            comments.add(new String(ch, start, length));
        }
    }

    /**
     * Records lexical events without implementing {@link ContentHandler}. The filter must accept this handler independently of the content handler.
     */
    private static final class RecordingLexicalHandler implements LexicalHandler {

        private final List<String> events = new ArrayList<>();

        @Override
        public void comment(final char[] ch, final int start, final int length) {
            events.add(new String(ch, start, length));
        }

        @Override
        public void endCDATA() {
            events.add("endCDATA");
        }

        @Override
        public void endDTD() {
            events.add("endDTD");
        }

        @Override
        public void endEntity(final String name) {
            events.add("endEntity " + name);
        }

        @Override
        public void startCDATA() {
            events.add("startCDATA");
        }

        @Override
        public void startDTD(final String name, final String publicId, final String systemId) {
            events.add("startDTD " + name + " " + publicId + " " + systemId);
        }

        @Override
        public void startEntity(final String name) {
            events.add("startEntity " + name);
        }
    }

    private static final String LEXICAL_HANDLER = "http://xml.org/sax/properties/lexical-handler";

    /**
     * Creates a filter that replaces the input comment with a different one and emits text for the content handler.
     *
     * @return The filter.
     * @throws TransformerConfigurationException if the stylesheet cannot be compiled.
     */
    private static XMLFilter newFilter() throws TransformerConfigurationException {
        return SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(
                "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:template match='/'><out><xsl:comment>output</xsl:comment>text</out></xsl:template></xsl:stylesheet>"));
    }

    /**
     * Checks that the filter owns the output handler even if the parent accepts a lexical handler for input events.
     * Other properties still go to the parent.
     *
     * @throws Exception if filter creation or property access fails.
     */
    @Test
    void delegatesOnlyUnrelatedPropertiesToParent() throws Exception {
        final XMLFilter filter = newFilter();
        final String other = "urn:test:other";
        assertThrows(SAXNotRecognizedException.class, () -> filter.getProperty(other));
        assertThrows(SAXNotRecognizedException.class, () -> filter.setProperty(other, "value"));
        final XMLFilterImpl parent = new XMLFilterImpl() {
            private Object value;

            @Override
            public Object getProperty(final String name) {
                assertEquals(other, name);
                return value;
            }

            @Override
            public void setProperty(final String name, final Object value) {
                assertEquals(other, name);
                this.value = value;
            }
        };
        filter.setParent(parent);
        final LexicalHandler lexical = new RecordingHandler();
        filter.setProperty(LEXICAL_HANDLER, lexical);
        assertSame(lexical, filter.getProperty(LEXICAL_HANDLER));
        filter.setProperty(other, "value");
        assertEquals("value", parent.getProperty(other));
        parent.setProperty(other, "changed");
        assertEquals("changed", filter.getProperty(other));
        filter.setProperty(LEXICAL_HANDLER, null);
        assertNull(filter.getProperty(LEXICAL_HANDLER));
    }

    /**
     * Tests callbacks that a particular XSLT provider may omit, including entity and CDATA boundaries.
     * The comment occupies a slice of the character buffer so forwarding the entire buffer would change the result.
     *
     * @throws SAXException if a callback fails.
     */
    @Test
    void forwardsLexicalCallbacksInOrder() throws SAXException {
        final RecordingLexicalHandler lexical = new RecordingLexicalHandler();
        final LexicalHandler result = new SecureXMLFilter.ResultHandler(new DefaultHandler(), lexical);
        result.startDTD("root", "public", "system");
        result.endDTD();
        result.startEntity("item");
        result.comment("[note]".toCharArray(), 1, 4);
        result.startCDATA();
        result.endCDATA();
        result.endEntity("item");
        assertEquals(Arrays.asList("startDTD root public system", "endDTD", "startEntity item", "note", "startCDATA", "endCDATA", "endEntity item"),
                lexical.events);
    }

    /**
     * Checks that a separate lexical handler does not suppress the Java 14 XML declaration callback or hide an exception from the content handler.
     * Invokes the interface method reflectively so the test compiles on Java 8.
     */
    @Test
    void forwardsXmlDeclarationToContentHandler() {
        final Method declaration;
        try {
            declaration = ContentHandler.class.getMethod("declaration", String.class, String.class, String.class);
        } catch (final NoSuchMethodException e) {
            Assumptions.abort("ContentHandler.declaration requires Java 14 or later");
            return;
        }
        final SAXException failure = new SAXException("declaration");
        final ContentHandler content = new DefaultHandler() {
            /**
             * Receives the declaration through the Java 14 interface.
             *
             * @param version The XML version.
             * @param encoding The declared encoding.
             * @param standalone The standalone declaration.
             * @throws SAXException on every call.
             */
            public void declaration(final String version, final String encoding, final String standalone) throws SAXException {
                assertEquals("1.0", version);
                assertEquals("UTF-8", encoding);
                assertEquals("yes", standalone);
                throw failure;
            }
        };
        final ContentHandler result = new SecureXMLFilter.ResultHandler(content, new RecordingHandler());
        assertSame(failure, assertThrows(InvocationTargetException.class, () -> declaration.invoke(result, "1.0", "UTF-8", "yes")).getCause());
    }

    /**
     * Checks that an explicit handler takes precedence over a content handler that also implements {@link LexicalHandler}.
     * Clearing the property restores the content handler as the fallback on the next parse.
     *
     * @throws Exception if filter creation, configuration or parsing fails.
     */
    @Test
    void prefersExplicitHandlerUntilCleared() throws Exception {
        final XMLFilter filter = newFilter();
        final RecordingHandler content = new RecordingHandler();
        final RecordingHandler lexical = new RecordingHandler();
        filter.setContentHandler(content);
        assertNull(filter.getProperty(LEXICAL_HANDLER));
        filter.setProperty(LEXICAL_HANDLER, lexical);
        filter.parse(SaxSurfaceTestSupport.rootInput());
        assertEquals(Collections.emptyList(), content.comments);
        assertEquals(Collections.singletonList("output"), lexical.comments);
        assertEquals("", lexical.text.toString());
        filter.setProperty(LEXICAL_HANDLER, null);
        assertNull(filter.getProperty(LEXICAL_HANDLER));
        filter.parse(SaxSurfaceTestSupport.rootInput());
        assertEquals(Collections.singletonList("output"), content.comments);
        assertEquals(Collections.singletonList("output"), lexical.comments);
        filter.setProperty(LEXICAL_HANDLER, content);
        filter.parse(SaxSurfaceTestSupport.rootInput());
        assertEquals(Arrays.asList("output", "output"), content.comments);
        assertEquals("texttexttext", content.text.toString());
    }

    /**
     * Checks that a failed registration leaves the previous handler in place, even before a parent exists.
     *
     * @throws Exception if filter creation or property access fails.
     */
    @Test
    void rejectsInvalidHandlerWithoutLosingRegistration() throws Exception {
        final XMLFilter filter = newFilter();
        final RecordingHandler lexical = new RecordingHandler();
        filter.setProperty(LEXICAL_HANDLER, lexical);
        assertThrows(SAXNotSupportedException.class, () -> filter.setProperty(LEXICAL_HANDLER, new DefaultHandler()));
        assertSame(lexical, filter.getProperty(LEXICAL_HANDLER));
        assertNull(filter.getParent());
    }

    /**
     * Checks that replacing the parent and clearing the content handler leave the lexical registration intact.
     * A lexical handler alone cannot receive the full transformation result.
     *
     * @throws Exception if filter creation, configuration or parsing fails.
     */
    @Test
    void retainsRegistrationAcrossHandlerAndParentChanges() throws Exception {
        final XMLFilter filter = newFilter();
        final RecordingHandler first = new RecordingHandler();
        final RecordingHandler second = new RecordingHandler();
        filter.setContentHandler(new DefaultHandler());
        filter.setProperty(LEXICAL_HANDLER, first);
        filter.parse(SaxSurfaceTestSupport.rootInput());
        filter.setProperty(LEXICAL_HANDLER, second);
        filter.setContentHandler(null);
        filter.setParent(SecureSAXParserFactory.newNSXMLReader());
        assertSame(second, filter.getProperty(LEXICAL_HANDLER));
        assertThrows(SAXException.class, () -> filter.parse(SaxSurfaceTestSupport.rootInput()));
        filter.setContentHandler(new DefaultHandler());
        filter.parse(SaxSurfaceTestSupport.rootInput());
        assertEquals(Collections.singletonList("output"), first.comments);
        assertEquals(Collections.singletonList("output"), second.comments);
    }

    /**
     * Checks both registration orders. The handler must see only the stylesheet's comment, even when a parent would accept the property for input comments.
     *
     * @param suppliedParent Whether to install a parent before registering the handlers.
     * @param lexicalFirst Whether to register the lexical handler before the content handler.
     * @throws Exception if filter creation, configuration or parsing fails.
     */
    @ParameterizedTest(name = "supplied parent = {0}, lexical first = {1}")
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void sendsOnlyTransformedCommentsToSeparateHandler(final boolean suppliedParent, final boolean lexicalFirst) throws Exception {
        final XMLFilter filter = newFilter();
        if (suppliedParent) {
            filter.setParent(SecureSAXParserFactory.newNSXMLReader());
        }
        final RecordingLexicalHandler lexical = new RecordingLexicalHandler();
        final StringBuilder text = new StringBuilder();
        final ContentHandler content = AttackTestSupport.capturingHandler(text);
        if (lexicalFirst) {
            filter.setProperty(LEXICAL_HANDLER, lexical);
            filter.setContentHandler(content);
        } else {
            filter.setContentHandler(content);
            filter.setProperty(LEXICAL_HANDLER, lexical);
        }
        filter.parse(AttackTestSupport.inputSource("<in><!--input--></in>"));
        assertEquals(Collections.singletonList("output"), lexical.events);
        assertEquals("text", text.toString());
        assertSame(content, filter.getContentHandler());
        assertSame(lexical, filter.getProperty(LEXICAL_HANDLER));
    }
}

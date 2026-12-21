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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.xml.transform.Templates;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.TemplatesHandler;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.Attributes;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

@Tag("trax")
class SecureTemplatesHandlerTest {

    private static class RecordingHandler extends DefaultHandler implements TemplatesHandler {

        final List<String> calls = new ArrayList<>();

        Templates templates;

        String systemId = "initial";

        @Override
        public void characters(final char[] ch, final int start, final int length) {
            calls.add("characters:" + start + ':' + length);
        }

        @Override
        public void endDocument() {
            calls.add("endDocument");
        }

        @Override
        public void endElement(final String uri, final String localName, final String qName) {
            calls.add("endElement:" + uri + ':' + localName + ':' + qName);
        }

        @Override
        public void endPrefixMapping(final String prefix) {
            calls.add("endPrefixMapping:" + prefix);
        }

        @Override
        public String getSystemId() {
            return systemId;
        }

        @Override
        public Templates getTemplates() {
            return templates;
        }

        @Override
        public void ignorableWhitespace(final char[] ch, final int start, final int length) {
            calls.add("ignorableWhitespace:" + start + ':' + length);
        }

        @Override
        public void processingInstruction(final String target, final String data) {
            calls.add("processingInstruction:" + target + ':' + data);
        }

        @Override
        public void setDocumentLocator(final Locator locator) {
            calls.add("setDocumentLocator");
        }

        @Override
        public void setSystemId(final String value) {
            systemId = value;
            calls.add("setSystemId:" + value);
        }

        @Override
        public void skippedEntity(final String name) {
            calls.add("skippedEntity:" + name);
        }

        @Override
        public void startDocument() {
            calls.add("startDocument");
        }

        @Override
        public void startElement(final String uri, final String localName, final String qName, final Attributes atts) {
            calls.add("startElement:" + uri + ':' + localName + ':' + qName);
        }

        @Override
        public void startPrefixMapping(final String prefix, final String uri) {
            calls.add("startPrefixMapping:" + prefix + ':' + uri);
        }
    }

    @Test
    void forwardsEveryTemplatesHandlerMethodAndWrapsTemplates() throws Exception {
        final RecordingHandler delegate = new RecordingHandler();
        delegate.templates = TransformerFactory.newInstance()
                .newTemplates(new StreamSource(new StringReader("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'/>")));
        final SecureTemplatesHandler handler = new SecureTemplatesHandler(delegate, new StylesheetCompilation(new ThreadLocal<>(), null, null, false));
        final char[] chars = { 'x', 'y' };
        handler.characters(chars, 1, 1);
        handler.endDocument();
        handler.endElement("u", "l", "q");
        handler.endPrefixMapping("p");
        handler.ignorableWhitespace(chars, 0, 2);
        handler.processingInstruction("target", "data");
        handler.setDocumentLocator(null);
        handler.setSystemId("system");
        handler.skippedEntity("entity");
        handler.startDocument();
        handler.startElement("u", "l", "q", null);
        handler.startPrefixMapping("p", "u");
        assertEquals("system", handler.getSystemId());
        assertInstanceOf(SecureTemplates.class, handler.getTemplates());
        assertEquals(12, delegate.calls.size());
    }

    /**
     * Checks that the XML declaration reaches the stylesheet handler under its captured resolver. The enclosing resolver must be restored
     * after both a successful callback and a provider failure.
     *
     * @param reject Whether the provider rejects the declaration.
     * @throws Exception If the callback fails unexpectedly.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void forwardsXmlDeclarationInCompilationScope(final boolean reject) throws Exception {
        final Method declaration = SaxSurfaceTestSupport.declarationMethod();
        final ThreadLocal<FallbackIgnoreURIResolver> active = new ThreadLocal<>();
        final FallbackIgnoreURIResolver outer = new FallbackIgnoreURIResolver(null, null, () -> false);
        final URIResolver captured = (href, base) -> null;
        final StylesheetCompilation compilation = new StylesheetCompilation(active, captured, null, false);
        final SAXException failure = new SAXException("declaration");
        final RecordingHandler delegate = new RecordingHandler() {
            public void declaration(final String version, final String encoding, final String standalone) throws SAXException {
                assertSame(captured, active.get().getDelegate());
                assertEquals("1.0", version);
                assertEquals("UTF-8", encoding);
                assertNull(standalone);
                calls.add("declaration");
                if (reject) {
                    throw failure;
                }
            }
        };
        final TemplatesHandler handler = new SecureTemplatesHandler(delegate, compilation);
        try (StylesheetCompilation.Scope ignored = StylesheetCompilation.use(active, outer)) {
            if (reject) {
                assertSame(failure, assertThrows(InvocationTargetException.class, () -> declaration.invoke(handler, "1.0", "UTF-8", null)).getCause());
            } else {
                declaration.invoke(handler, "1.0", "UTF-8", null);
            }
            assertSame(outer, active.get());
            assertEquals(Collections.singletonList("declaration"), delegate.calls);
        }
    }

    /**
     * Checks that interleaved SAX callbacks select their own resolvers and that an interrupted compilation restores the enclosing handler
     * and then the factory. Neither handler receives an endDocument event after the failure.
     *
     * @throws Exception If resolving the test references fails.
     */
    @Test
    void nestedHandlerFailureRestoresBothResolvers() throws Exception {
        final ThreadLocal<FallbackIgnoreURIResolver> active = new ThreadLocal<>();
        final DOMSource current = new DOMSource();
        final DOMSource outer = new DOMSource();
        final DOMSource inner = new DOMSource();
        final FallbackIgnoreURIResolver installed = new FallbackIgnoreURIResolver((href, base) -> current, null, () -> false, active);
        final IllegalStateException failure = new IllegalStateException("stop");
        final TemplatesHandler nested = new SecureTemplatesHandler(new RecordingHandler() {
            @Override
            public void startDocument() {
                assertSame(inner, assertDoesNotThrow(() -> installed.resolve("inner.xsl", null)));
                throw failure;
            }
        }, new StylesheetCompilation(active, (href, base) -> inner, null, false));
        final TemplatesHandler handler = new SecureTemplatesHandler(new RecordingHandler() {
            @Override
            public void startDocument() {
                assertSame(outer, assertDoesNotThrow(() -> installed.resolve("outer.xsl", null)));
                assertSame(failure, assertThrows(IllegalStateException.class, nested::startDocument));
                assertSame(outer, assertDoesNotThrow(() -> installed.resolve("outer.xsl", null)));
                throw failure;
            }
        }, new StylesheetCompilation(active, (href, base) -> outer, null, false));
        assertSame(failure, assertThrows(IllegalStateException.class, handler::startDocument));
        assertSame(current, installed.resolve("after.xsl", null));
    }

    @Test
    void preservesNullTemplates() {
        final RecordingHandler delegate = new RecordingHandler();
        assertNull(new SecureTemplatesHandler(delegate, new StylesheetCompilation(new ThreadLocal<>(), null, null, false)).getTemplates());
        assertSame(null, delegate.templates);
    }
}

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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import javax.xml.transform.Result;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamResult;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.LocatorImpl;

@Tag("trax")
class SecureTransformerHandlerTest {

    /**
     * Counts XML declarations and optionally rejects them with the supplied exception.
     */
    private static final class DeclarationHandler extends DefaultHandler2 implements TransformerHandler {

        private int declarationCount;
        private final IllegalStateException failure;
        private final Transformer transformer;

        DeclarationHandler(final Transformer transformer, final IllegalStateException failure) {
            this.transformer = transformer;
            this.failure = failure;
        }

        public void declaration(final String version, final String encoding, final String standalone) {
            declarationCount++;
            assertEquals("1.1", version);
            assertEquals("UTF-16", encoding);
            assertEquals("no", standalone);
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public String getSystemId() {
            return fail("Unexpected call to getSystemId()");
        }

        @Override
        public Transformer getTransformer() {
            return transformer;
        }

        @Override
        public void setResult(final Result result) {
            fail("Unexpected call to setResult(Result)");
        }

        @Override
        public void setSystemId(final String systemId) {
            fail("Unexpected call to setSystemId(String)");
        }
    }

    @Test
    void adoptsAResolverTheHandlersTransformerCarries() throws Exception {
        final SAXTransformerFactory factory = (SAXTransformerFactory) TransformerFactory.newInstance();
        final TransformerHandler delegate = factory.newTransformerHandler();
        // An implementation may seed the handler's transformer from the Templates it was built with; that resolver must survive the wrapping.
        final URIResolver carried = (href, base) -> null;
        delegate.getTransformer().setURIResolver(carried);
        final SecureTransformerHandler handler = new SecureTransformerHandler(delegate, null, null, false);
        assertSame(carried, handler.getTransformer().getURIResolver(), "the resolver the handler's transformer carried must survive the wrapping");
    }

    @Test
    void forwardsEveryTransformerHandlerMethod() throws Exception {
        final SAXTransformerFactory factory = (SAXTransformerFactory) TransformerFactory.newInstance();
        final SecureTransformerHandler handler = new SecureTransformerHandler(factory.newTransformerHandler(), null, null, false);
        final char[] chars = { 'x' };
        handler.setResult(new StreamResult(new StringWriter()));
        handler.setDocumentLocator(new LocatorImpl());
        handler.setSystemId("system");
        handler.startDocument();
        handler.startDTD("root", null, null);
        handler.endDTD();
        handler.startPrefixMapping("p", "urn:test");
        handler.startElement("", "root", "root", new AttributesImpl());
        handler.startCDATA();
        handler.characters(chars, 0, 1);
        handler.ignorableWhitespace(chars, 0, 1);
        handler.comment(chars, 0, 1);
        handler.endCDATA();
        handler.processingInstruction("t", "d");
        handler.notationDecl("n", "p", "s");
        handler.unparsedEntityDecl("e", "p", "s", "n");
        handler.startEntity("e");
        handler.endEntity("e");
        handler.skippedEntity("e");
        handler.endElement("", "root", "root");
        handler.endPrefixMapping("p");
        handler.endDocument();
        assertEquals("system", handler.getSystemId());
        assertInstanceOf(SecureTransformer.class, handler.getTransformer());
    }

    /**
     * Checks that the transformer handler receives the XML declaration exactly once and that any unchecked exception reaches the caller unchanged.
     *
     * @param reject Whether the provider rejects the declaration.
     * @throws Exception If the transformer cannot be created or the callback fails unexpectedly.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void forwardsXmlDeclarationAndPropagatesFailure(final boolean reject) throws Exception {
        final Method declaration = SaxSurfaceTestSupport.declarationMethod();
        final IllegalStateException failure = reject ? new IllegalStateException("declaration") : null;
        final DeclarationHandler delegate = new DeclarationHandler(TransformerFactory.newInstance().newTransformer(), failure);
        final TransformerHandler handler = new SecureTransformerHandler(delegate, null, null, false);
        if (reject) {
            assertSame(failure, assertThrows(InvocationTargetException.class, () -> declaration.invoke(handler, "1.1", "UTF-16", "no")).getCause());
        } else {
            declaration.invoke(handler, "1.1", "UTF-16", "no");
        }
        assertEquals(1, delegate.declarationCount);
    }
}

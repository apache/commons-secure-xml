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

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.net.URL;

import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.sax.SAXTransformerFactory;

import org.junit.jupiter.api.Assumptions;
import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

/**
 * Shared support for testing SAX handlers and filters.
 */
final class SaxSurfaceTestSupport {

    /**
     * Looks up the XML declaration callback on the SAX interface so the tests exercise normal dispatch while compiling against Java 8.
     * Aborts the test if the runtime lacks this Java 14 method.
     *
     * @return The XML declaration callback.
     */
    static Method declarationMethod() {
        try {
            return ContentHandler.class.getMethod("declaration", String.class, String.class, String.class);
        } catch (final NoSuchMethodException e) {
            return Assumptions.abort("ContentHandler.declaration requires Java 14 or later");
        }
    }

    /**
     * Feeds the input's SAX events into the handler through a secure, namespace-aware reader so the test isolates what the transform resolves.
     */
    static void feed(final ContentHandler handler, final InputSource input) throws Exception {
        final SAXParserFactory factory = SecureSAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        final XMLReader reader = factory.newSAXParser().getXMLReader();
        reader.setContentHandler(handler);
        reader.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        reader.parse(input);
    }

    /**
     * Opens a fixture under {@code leaked/} as an {@link InputSource} preserving its system ID, so relative hrefs resolve normally.
     */
    static InputSource resourceInput(final String name) throws IOException {
        final URL url = AttackTestSupport.resourceUrl(name);
        final InputSource input = new InputSource(url.openStream());
        input.setSystemId(url.toString());
        return input;
    }

    /**
     * A benign {@code <root/>} input document.
     */
    static InputSource rootInput() {
        return new InputSource(new StringReader("<root/>"));
    }

    /**
     * The secure factory, as its runtime {@link SAXTransformerFactory} type.
     */
    static SAXTransformerFactory secureFactory() {
        return (SAXTransformerFactory) SecureTransformerFactory.newInstance();
    }

    private SaxSurfaceTestSupport() {
    }
}

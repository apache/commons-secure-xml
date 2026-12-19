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
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

import javax.xml.XMLConstants;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamResult;

import org.xml.sax.Attributes;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.ext.Locator2;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.NamespaceSupport;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * Forwards augmented SAX events from a single validation to an XML serializer. The validator supplies the SAX events, so the serializer never parses
 * the original input.
 * <p>
 * Xerces can supply a qualified default attribute with its namespace URI but no prefix. A default namespace applies only to elements, so the serializer
 * must reuse or declare a nonempty prefix for that attribute.
 * </p>
 * <p>
 * Explicit attributes and schema defaults reach the serializer as character values. For XML 1.1, {@link Xml11Writer} preserves characters that
 * the serializer can emit literally but an XML parser cannot read back unchanged.
 * </p>
 */
final class ValidationSerializer extends XMLFilterImpl {

    /**
     * The JDK serializer can write literal XML 1.1 restricted characters, NEL and LINE SEPARATOR in attributes. Restricted characters require
     * references. On reparsing, end-of-line handling converts the other two to line feeds, which attribute-value normalization turns into spaces.
     * <p>
     * Write references after serialization. Replacing NEL with {@code &#133;} in a SAX attribute would cause the serializer to escape the ampersand
     * and write {@code &amp;#133;}. At the writer, we can replace only literal characters and leave existing references intact.
     * </p>
     */
    private static final class Xml11Writer extends Writer {

        /**
         * Tests for characters that need special handling after XML 1.1 serialization (sections 2.2 and 2.11).
         * The range from U+007F to U+009F includes NEL (U+0085) between two ranges of restricted characters.
         *
         * @param ch the serialized character.
         * @return whether the character is an XML 1.1 restricted character, NEL or LINE SEPARATOR.
         */
        private static boolean needsReference(final char ch) {
            if (ch < 0x20) {
                return ch != 0 && ch != '\t' && ch != '\n' && ch != '\r';
            }
            return ch >= 0x7F && ch <= 0x9F || ch == 0x2028;
        }

        private final Writer out;

        Xml11Writer(final StreamResult result) {
            final Writer writer = result.getWriter();
            out = writer != null ? writer : new OutputStreamWriter(result.getOutputStream(), StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            // The caller or SecureValidator owns the destination.
            flush();
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void write(final char[] chars, final int offset, final int length) throws IOException {
            final int end = offset + length;
            int start = offset;
            for (int i = offset; i < end; i++) {
                if (needsReference(chars[i])) {
                    if (start < i) {
                        out.write(chars, start, i - start);
                    }
                    out.write("&#" + (int) chars[i] + ";");
                    start = i + 1;
                }
            }
            if (start < end) {
                out.write(chars, start, end - start);
            }
        }
    }

    /**
     * Creates a serializer for the validator's augmented SAX events. The identity handler only receives events. All parsing stays on the secure reader.
     *
     * @param factory the provider of the identity handler.
     * @param result the original destination.
     * @param xml11 whether the input document uses XML 1.1.
     * @return a fresh XML serializer.
     * @throws SAXException if the provider cannot create a SAX serializer.
     */
    private static TransformerHandler newSerializer(final TransformerFactory factory, final StreamResult result, final boolean xml11) throws SAXException {
        final String encoding = result.getWriter() instanceof OutputStreamWriter ? ((OutputStreamWriter) result.getWriter()).getEncoding() : null;
        final Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        // Xalan 2.7.3 emits separate, illegal character references for a surrogate pair outside UTF-16 mode. Use the platform serializer when
        // the declaration must specify XML 1.1 or a writer requires an encoding other than UTF-8 or UTF-16.
        final boolean xalan = TransformerFactories.isXalan(factory);
        final boolean utf8 = StandardCharsets.UTF_8.equals(charset);
        final boolean usePlatform = xalan && (xml11 || !utf8 && !StandardCharsets.UTF_16.equals(charset));
        final TransformerFactory provider = usePlatform ? TransformerFactories.newDefaultInstance() : factory;
        if (!(provider instanceof SAXTransformerFactory)) {
            throw new SAXException("Cannot serialize validation results with " + provider.getClass().getName() + ": SAXTransformerFactory required");
        }
        try {
            provider.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            final TransformerHandler handler = ((SAXTransformerFactory) provider).newTransformerHandler();
            final Transformer transformer = handler.getTransformer();
            // A document rooted at <html> must still be serialized as XML.
            transformer.setOutputProperty(OutputKeys.METHOD, "xml");
            if (xml11) {
                transformer.setOutputProperty(OutputKeys.VERSION, "1.1");
            }
            if (!usePlatform && xalan && utf8) {
                transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-16");
                if (result.getWriter() != null) {
                    // A caller-supplied Writer controls the actual byte encoding.
                    transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
                }
            } else if (encoding != null || xml11 && result.getWriter() == null) {
                transformer.setOutputProperty(OutputKeys.ENCODING, charset.name());
            }
            return handler;
        } catch (final TransformerConfigurationException e) {
            throw new SAXException("Cannot create a serializer for the validation result", e);
        }
    }

    private final TransformerFactory factory;
    private Locator locator;
    private final NamespaceSupport namespaces = new NamespaceSupport();
    private boolean pending;
    private final StreamResult result;
    private Xml11Writer xml11Writer;

    ValidationSerializer(final TransformerFactory factory, final StreamResult result) {
        this.factory = factory;
        this.result = result;
    }

    private void beginElement() throws SAXException {
        if (!pending) {
            beginOutput();
            namespaces.pushContext();
            pending = true;
        }
    }

    private void beginOutput() throws SAXException {
        if (getContentHandler() == null) {
            final boolean xml11 = locator instanceof Locator2 && "1.1".equals(((Locator2) locator).getXMLVersion());
            // Read the encoding for the XML declaration before Xml11Writer hides the caller's OutputStreamWriter.getEncoding().
            final TransformerHandler serializer = newSerializer(factory, result, xml11);
            if (xml11) {
                xml11Writer = new Xml11Writer(result);
                serializer.setResult(new StreamResult(xml11Writer));
            } else {
                serializer.setResult(result);
            }
            setContentHandler(serializer);
            if (locator != null) {
                super.setDocumentLocator(locator);
            }
            super.startDocument();
        }
    }

    @Override
    public void endDocument() throws SAXException {
        super.endDocument();
        // A handler may leave its writer unflushed. Flushing the underlying byte stream cannot drain the UTF-8 encoder we created for a stream or file.
        if (xml11Writer != null && result.getWriter() == null) {
            try {
                xml11Writer.flush();
            } catch (final IOException e) {
                throw new SAXException(e);
            }
        }
    }

    @Override
    public void endElement(final String uri, final String localName, final String qName) throws SAXException {
        super.endElement(uri, localName, qName);
        for (final Enumeration<?> prefixes = namespaces.getDeclaredPrefixes(); prefixes.hasMoreElements();) {
            super.endPrefixMapping((String) prefixes.nextElement());
        }
        namespaces.popContext();
    }

    @Override
    public void endPrefixMapping(final String prefix) {
        // endElement already closed both the incoming and generated mappings.
    }

    private String prefixFor(final String uri) throws SAXException {
        final Enumeration<?> prefixes = namespaces.getPrefixes(uri);
        if (prefixes.hasMoreElements()) {
            return (String) prefixes.nextElement();
        }
        int index = 0;
        String prefix;
        do {
            prefix = "ns" + index++;
        } while (namespaces.getURI(prefix) != null);
        startPrefixMapping(prefix, uri);
        return prefix;
    }

    @Override
    public void processingInstruction(final String target, final String data) throws SAXException {
        beginOutput();
        // An internal entity can introduce an actual NEL, LINE SEPARATOR or restricted character here. Reject it before Xml11Writer
        // turns it into a reference, which a parser would read as literal text inside a processing instruction.
        if (xml11Writer != null && data != null) {
            for (int i = 0; i < data.length(); i++) {
                if (Xml11Writer.needsReference(data.charAt(i))) {
                    throw new SAXException("Cannot preserve character 0x" + Integer.toHexString(data.charAt(i)) + " in an XML 1.1 processing instruction");
                }
            }
        }
        super.processingInstruction(target, data);
    }

    @Override
    public void setDocumentLocator(final Locator locator) {
        this.locator = locator;
    }

    @Override
    public void startDocument() {
        // Xerces calls startDocument before reading the XML declaration. Wait for the first output event to read the actual version.
    }

    @Override
    public void startElement(final String uri, final String localName, final String qName, final Attributes attributes) throws SAXException {
        beginElement();
        AttributesImpl fixed = null;
        for (int i = 0; i < attributes.getLength(); i++) {
            final String attributeUri = attributes.getURI(i);
            if (!attributeUri.isEmpty() && attributes.getQName(i).indexOf(':') < 0) {
                if (fixed == null) {
                    fixed = new AttributesImpl(attributes);
                }
                fixed.setQName(i, prefixFor(attributeUri) + ":" + attributes.getLocalName(i));
            }
        }
        pending = false;
        super.startElement(uri, localName, qName, fixed == null ? attributes : fixed);
    }

    @Override
    public void startPrefixMapping(final String prefix, final String uri) throws SAXException {
        beginElement();
        namespaces.declarePrefix(prefix, uri);
        super.startPrefixMapping(prefix, uri);
    }
}

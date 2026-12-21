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
import java.nio.charset.CharsetEncoder;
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
     * @param writer the caller's writer, or {@code null} for a byte stream.
     * @param writerCharset the caller's writer encoding, or {@code null} if unknown or writing to a byte stream.
     * @param xml11 whether the input document uses XML 1.1.
     * @return a fresh XML serializer.
     * @throws SAXException if the provider cannot create a SAX serializer.
     */
    private static TransformerHandler newSerializer(final TransformerFactory factory, final Writer writer, final Charset writerCharset, final boolean xml11)
            throws SAXException {
        final Charset charset = writerCharset == null ? StandardCharsets.UTF_8 : writerCharset;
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
                if (writer != null) {
                    // A caller-supplied Writer controls the actual byte encoding.
                    transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
                }
            } else if (writerCharset != null || xml11 && writer == null) {
                transformer.setOutputProperty(OutputKeys.ENCODING, charset.name());
            }
            return handler;
        } catch (final TransformerConfigurationException e) {
            throw new SAXException("Cannot create a serializer for the validation result", e);
        }
    }

    private final TransformerFactory factory;
    private Locator locator;

    /**
     * Checks literal markup only when the writer has a known encoding with a limited character repertoire.
     */
    private CharsetEncoder markupEncoder;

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
            // Use the same encoding for the XML declaration and the markup checks before Xml11Writer hides the caller's writer.
            final Writer writer = result.getWriter();
            final String encoding = writer instanceof OutputStreamWriter ? ((OutputStreamWriter) writer).getEncoding() : null;
            final Charset charset = encoding == null ? null : Charset.forName(encoding);
            if (charset != null && !charset.contains(StandardCharsets.UTF_8)) {
                markupEncoder = charset.newEncoder();
            }
            final TransformerHandler serializer = newSerializer(factory, writer, charset, xml11);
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

    /**
     * Checks whether the destination encoding can represent XML names and processing instructions.
     *
     * <p>
     * Serializers differ in how they handle unencodable characters. Saxon can reject an unencodable name, while the JDK serializer can pass it
     * through to an {@link OutputStreamWriter} that silently substitutes a question mark. For example, a US-ASCII writer can turn {@code <café/>}
     * into malformed XML ({@code <caf?/>}) or change the data in {@code <?format café?>} without reporting an error.
     * </p>
     *
     * <p>
     * Checking the SAX events here gives callers a consistent {@link SAXException} across providers. The serializer can use character references
     * in text and attribute values. XML names forbid references and processing instructions treat them as literal text.
     * </p>
     *
     * @param value the name or processing instruction content to write.
     * @param context the kind of markup to identify in the error message.
     * @throws SAXException if the writer cannot encode the markup.
     */
    private void checkEncoding(final String value, final String context) throws SAXException {
        if (markupEncoder == null) {
            return;
        }
        final Charset charset = markupEncoder.charset();
        // Java 8's X11 encoder requires an array-backed input buffer and can substitute '?' even when asked to report unmappable characters.
        final boolean encodable = "x-COMPOUND_TEXT".equals(charset.name()) ? value.equals(new String(value.getBytes(charset), charset))
                : markupEncoder.canEncode(value);
        if (!encodable) {
            throw new SAXException("Cannot encode " + context + " in " + charset.name());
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
        // SAX permits null for absent data. The JDK serializer calls length() on the supplied string.
        final String content = data == null ? "" : data;
        checkEncoding(target, "processing instruction target");
        checkEncoding(content, "processing instruction data");
        // The delegate sees only our SAXResult. Both the JDK and Xerces validators can pass a CR from an internal entity through unchanged,
        // and the JDK identity transformer can then write it literally without error. Check before forwarding the event because XML 1.0 and 1.1
        // normalize CR and CRLF to LF on reparsing (section 2.11). Character references, including those from Xml11Writer, are literal text here.
        for (int i = 0; i < content.length(); i++) {
            final char ch = content.charAt(i);
            if (ch == '\r' || xml11Writer != null && Xml11Writer.needsReference(ch)) {
                final String version = xml11Writer == null ? "1.0" : "1.1";
                throw new SAXException("Cannot preserve character 0x" + Integer.toHexString(ch) + " in an XML " + version + " processing instruction");
            }
        }
        super.processingInstruction(target, content);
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
        checkEncoding(qName.isEmpty() ? localName : qName, "element name");
        AttributesImpl fixed = null;
        for (int i = 0; i < attributes.getLength(); i++) {
            final String attributeUri = attributes.getURI(i);
            String name = attributes.getQName(i);
            if (!attributeUri.isEmpty() && name.indexOf(':') < 0) {
                if (fixed == null) {
                    fixed = new AttributesImpl(attributes);
                }
                name = prefixFor(attributeUri) + ":" + attributes.getLocalName(i);
                fixed.setQName(i, name);
            }
            checkEncoding(name.isEmpty() ? attributes.getLocalName(i) : name, "attribute name");
        }
        pending = false;
        super.startElement(uri, localName, qName, fixed == null ? attributes : fixed);
    }

    @Override
    public void startPrefixMapping(final String prefix, final String uri) throws SAXException {
        beginElement();
        // A namespace declaration can be the only occurrence of the prefix.
        checkEncoding(prefix, "namespace prefix");
        namespaces.declarePrefix(prefix, uri);
        super.startPrefixMapping(prefix, uri);
    }
}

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

import java.io.OutputStreamWriter;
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
 * the original input. Xerces can supply a qualified default attribute with its namespace URI but no prefix. A default namespace applies only to elements,
 * so the serializer must reuse or declare a nonempty prefix for that attribute.
 */
final class ValidationSerializer extends XMLFilterImpl {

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
            } else if (encoding != null) {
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
            final TransformerHandler serializer = newSerializer(factory, result, xml11);
            serializer.setResult(result);
            setContentHandler(serializer);
            if (locator != null) {
                super.setDocumentLocator(locator);
            }
            super.startDocument();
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

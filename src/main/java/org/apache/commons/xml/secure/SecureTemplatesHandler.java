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

import java.util.Objects;

import javax.xml.transform.Templates;
import javax.xml.transform.sax.TemplatesHandler;

import org.xml.sax.Attributes;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;

/**
 * Uses the resolver captured at handler creation for every stage of stylesheet compilation.
 *
 * <p>
 * Scope each call separately because another handler can receive events between two calls, and a failed parse may never deliver {@code endDocument()}.
 * The resulting templates retain the same resolver for runtime {@code document()} calls.
 * </p>
 */
final class SecureTemplatesHandler implements TemplatesHandler {

    private final TemplatesHandler delegate;
    private final StylesheetCompilation compilation;

    /**
     * Wraps a provider's stylesheet handler.
     *
     * @param delegate The provider's handler.
     * @param compilation The settings captured when the handler was created.
     */
    SecureTemplatesHandler(final TemplatesHandler delegate, final StylesheetCompilation compilation) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.compilation = compilation;
    }

    @Override
    public void characters(final char[] ch, final int start, final int length) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.characters(ch, start, length);
        }
    }

    /**
     * Forwards the XML declaration to the stylesheet handler within its compilation scope on Java 14 and later.
     *
     * @param version The XML version.
     * @param encoding The declared encoding.
     * @param standalone The standalone declaration.
     * @throws SAXException if the handler rejects the declaration.
     * @since 1.1.2
     */
    public void declaration(final String version, final String encoding, final String standalone) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            ContentHandlers.declaration(delegate, version, encoding, standalone);
        }
    }

    @Override
    public void endDocument() throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.endDocument();
        }
    }

    @Override
    public void endElement(final String uri, final String localName, final String qName) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.endElement(uri, localName, qName);
        }
    }

    @Override
    public void endPrefixMapping(final String prefix) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.endPrefixMapping(prefix);
        }
    }

    @Override
    public String getSystemId() {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            return delegate.getSystemId();
        }
    }

    @Override
    public Templates getTemplates() {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            return compilation.secure(delegate.getTemplates());
        }
    }

    @Override
    public void ignorableWhitespace(final char[] ch, final int start, final int length) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.ignorableWhitespace(ch, start, length);
        }
    }

    @Override
    public void processingInstruction(final String target, final String data) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.processingInstruction(target, data);
        }
    }

    @Override
    public void setDocumentLocator(final Locator locator) {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.setDocumentLocator(locator);
        }
    }

    @Override
    public void setSystemId(final String systemID) {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.setSystemId(systemID);
        }
    }

    @Override
    public void skippedEntity(final String name) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.skippedEntity(name);
        }
    }

    @Override
    public void startDocument() throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.startDocument();
        }
    }

    @Override
    public void startElement(final String uri, final String localName, final String qName, final Attributes atts) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.startElement(uri, localName, qName, atts);
        }
    }

    @Override
    public void startPrefixMapping(final String prefix, final String uri) throws SAXException {
        try (StylesheetCompilation.Scope ignored = compilation.enter()) {
            delegate.startPrefixMapping(prefix, uri);
        }
    }
}

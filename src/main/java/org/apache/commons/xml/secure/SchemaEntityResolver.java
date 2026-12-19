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

import java.io.StringReader;
import java.nio.file.Paths;

import javax.xml.XMLConstants;

import org.w3c.dom.ls.LSInput;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.InputSource;
import org.xml.sax.ext.DefaultHandler2;

/**
 * Adapts the schema factory's caller-supplied resource resolver to the SAX reader parsing the schema document.
 * The reader's own {@link FallbackIgnoreEntityResolver2} handles declined requests, including strict mode.
 * {@link DefaultHandler2} forwards a two-argument request with no base URI and supplies no synthetic external subset.
 */
final class SchemaEntityResolver extends DefaultHandler2 {

    /**
     * Copies the identifiers and selects the first available input in {@link LSInput} priority order.
     *
     * @param input The resolver's answer.
     * @return The SAX input, or {@code null} if the answer supplies neither content nor a usable system identifier.
     */
    private static InputSource toInputSource(final LSInput input) {
        final InputSource source = new InputSource();
        source.setPublicId(input.getPublicId());
        // SAX has no separate base URI. Resolve the returned ID against its own base so nested references follow the mapping.
        final String systemId = input.getSystemId();
        if (systemId != null && !systemId.isEmpty()) {
            // Match the JDK and Xerces without accessing the working directory for an absolute ID or an absolute base.
            source.setSystemId(FallbackIgnoreEntityResolver2.absoluteSystemId(input.getBaseURI(), systemId, () -> Paths.get("").toUri()));
        }
        source.setCharacterStream(input.getCharacterStream());
        if (source.getCharacterStream() != null) {
            return source;
        }
        source.setByteStream(input.getByteStream());
        if (source.getByteStream() == null) {
            final String data = input.getStringData();
            if (data != null && !data.isEmpty()) {
                source.setCharacterStream(new StringReader(data));
                return source;
            }
            if (source.getSystemId() == null) {
                // Never turn an empty answer into permission to open the originally requested URI.
                return null;
            }
        }
        source.setEncoding(input.getEncoding());
        return source;
    }

    private final LSResourceResolver resolver;

    /**
     * Constructs a resolver for one schema compilation.
     *
     * @param resolver The caller's resource resolver.
     */
    SchemaEntityResolver(final LSResourceResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId) {
        final LSInput input = resolver.resolveResource(XMLConstants.XML_DTD_NS_URI, null, publicId, systemId, baseURI);
        return input == null ? null : toInputSource(input);
    }
}

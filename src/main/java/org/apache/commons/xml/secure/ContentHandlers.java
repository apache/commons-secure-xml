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

import java.lang.invoke.MethodHandle;

import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

/**
 * Forwards XML declarations through the SAX {@code ContentHandler.declaration(String, String, String)} callback introduced in the
 * <a href="https://docs.oracle.com/en/java/javase/14/docs/api/java.xml/org/xml/sax/ContentHandler.html">Java SE 14 API specification</a>.
 */
final class ContentHandlers {

    /**
     * The XML declaration callback added in Java 14, or {@code null} on earlier runtimes.
     */
    private static final MethodHandle MH_declaration =
            MethodHandleFactory.findVirtual(ContentHandler.class, "declaration", void.class, String.class, String.class, String.class);

    /**
     * Forwards the XML declaration when the runtime supports it.
     *
     * <p>
     * The default {@code ContentHandler.declaration} method does nothing. To forward the event while compiling against Java 8, the wrappers
     * omit {@code @Override} and use a method handle to invoke the Java 14 callback through the public SAX interface.
     * </p>
     *
     * @param handler The recipient of the declaration.
     * @param version The XML version.
     * @param encoding The declared encoding.
     * @param standalone The standalone declaration.
     * @throws SAXException if the handler rejects the declaration.
     */
    static void declaration(final ContentHandler handler, final String version, final String encoding, final String standalone) throws SAXException {
        if (MH_declaration != null) {
            try {
                MH_declaration.invokeExact(handler, version, encoding, standalone);
            } catch (final SAXException | RuntimeException | Error e) {
                throw e;
            } catch (final Throwable e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private ContentHandlers() {
        // Static methods only.
    }
}

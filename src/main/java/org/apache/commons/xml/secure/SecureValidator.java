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

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;

import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.TransformerFactoryConfigurationError;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Validator;

import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;

/**
 * {@link Validator} wrapper that supplies a secure reader for stream sources and SAX inputs without a reader.
 *
 * <p>
 * The {@link LSResourceResolver} ignores schema locations that the caller's resolver leaves unresolved. {@link #reset()} restores the initial
 * ignore-all resolver.
 * </p>
 */
final class SecureValidator extends Validator {

    /**
     * Captures a caller-owned destination once. A custom result may open a new stream on every getter call, and serializers may call a getter repeatedly.
     *
     * @param result the caller's result.
     * @return a result holding the supplied writer or stream, or {@code null} for a system ID alone.
     */
    private static StreamResult callerDestination(final StreamResult result) {
        final Writer writer = result.getWriter();
        if (writer != null) {
            return new StreamResult(writer);
        }
        final OutputStream stream = result.getOutputStream();
        return stream == null ? null : new StreamResult(stream);
    }

    /**
     * Resolves a local file system ID for the input file comparison or for opening the output.
     *
     * <p>
     * {@link Paths#get(URI)} rejects a query, a fragment or an opaque URI such as {@code file:relative.xml} even when the reader can open that URL.
     * Account for these forms only when comparing files with {@link Files#isSameFile(Path, Path)}.
     * The reader still receives the original system ID, and the output must identify a writable file directly.
     * </p>
     *
     * @param systemId the system ID of a stream source or result.
     * @param input whether the system ID identifies the input.
     * @return the corresponding path, or {@code null} for a non-file URI.
     */
    private static Path filePath(final String systemId, final boolean input) {
        // Strip the suffix before decoding so %3F and %23 remain part of the name, including in opaque file URLs.
        final String location = input ? systemId.split("[?#]", 2)[0] : systemId;
        final String id = location.replace(File.separatorChar, '/').replace(" ", "%20");
        final URI uri = URI.create(id.replaceFirst("(?i)^file://localhost/", "file:///"));
        if ("file".equalsIgnoreCase(uri.getScheme())) {
            return input && uri.isOpaque() ? Paths.get(uri.getSchemeSpecificPart()) : Paths.get(uri);
        }
        // A Windows drive letter can look like a URI scheme.
        if (new File(location).isAbsolute() && location.indexOf('%') < 0) {
            return Paths.get(location);
        }
        return uri.isAbsolute() ? null : Paths.get(Paths.get("").toUri().resolve(uri));
    }

    /**
     * Opens a file destination so escaped file names work with Xalan and validation failures cannot leave the file open.
     *
     * @param source the input already captured by the secure SAX source.
     * @param systemId the output system ID.
     * @return a stream to close after validation.
     * @throws IllegalArgumentException if the destination is missing, unsupported or the input file itself.
     * @throws IOException if the file cannot be opened.
     */
    static OutputStream openFile(final InputSource source, final String systemId) throws IOException {
        if (systemId == null) {
            throw new IllegalArgumentException("StreamResult requires a writer, output stream or system ID");
        }
        final Path output = filePath(systemId, false);
        if (output == null) {
            // Xalan and the JDK can silently treat a non-file URI as a local file name and leave its stream open.
            throw new IllegalArgumentException("Supply a writer or output stream for a non-file StreamResult");
        }
        if (source.getCharacterStream() == null && source.getByteStream() == null && source.getSystemId() != null && Files.exists(output)) {
            final Path input = filePath(source.getSystemId(), true);
            if (input != null && Files.isSameFile(input, output)) {
                throw new IllegalArgumentException("StreamResult would overwrite the input file");
            }
        }
        return Files.newOutputStream(output);
    }

    private final Validator delegate;

    private final FallbackIgnoreLSResourceResolver floor = new FallbackIgnoreLSResourceResolver(null);

    /**
     * Parser selection captured by the schema for validators that cannot report {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER}.
     */
    private final boolean schemaOverrideDefaultParser;

    /**
     * Constructs a new instance.
     *
     * @param delegate The delegate to wrap. Must not be {@code null}.
     * @param schemaOverrideDefaultParser Whether the schema uses provider discovery for its parsers.
     * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
     */
    SecureValidator(final Validator delegate, final boolean schemaOverrideDefaultParser) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.schemaOverrideDefaultParser = schemaOverrideDefaultParser;
        // Block xsi:schemaLocation resolution; neither the JDK nor Xerces reliably propagates the factory's resolver to its Validators. The floor is a
        // non-removable lower bound: a caller opts specific lookups in by setting their own resolver, but cannot drop the ignore-all block.
        delegate.setResourceResolver(floor);
    }

    @Override
    public ErrorHandler getErrorHandler() {
        return delegate.getErrorHandler();
    }

    @Override
    public boolean getFeature(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return delegate.getFeature(name);
    }

    @Override
    public Object getProperty(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
        return delegate.getProperty(name);
    }

    @Override
    public LSResourceResolver getResourceResolver() {
        return floor.getDelegate();
    }

    /**
     * Gets the validator's current parser selection, including changes made by {@link #setFeature(String, boolean)} or {@link #reset()}.
     *
     * @return Whether to use provider discovery for the reader and serializer.
     */
    private boolean overrideDefaultParser() {
        try {
            return delegate.getFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER);
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            return schemaOverrideDefaultParser;
        }
    }

    @Override
    public void reset() {
        delegate.reset();
        floor.setDelegate(null);
        delegate.setResourceResolver(floor);
    }

    @Override
    public void setErrorHandler(final ErrorHandler errorHandler) {
        delegate.setErrorHandler(errorHandler);
    }

    @Override
    public void setFeature(final String name, final boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        delegate.setFeature(name, value);
    }

    @Override
    public void setProperty(final String name, final Object object) throws SAXNotRecognizedException, SAXNotSupportedException {
        delegate.setProperty(name, object);
    }

    @Override
    public void setResourceResolver(final LSResourceResolver resourceResolver) {
        // Route a caller resolver through the floor instead of replacing it, so the ignore-all lower bound cannot be removed.
        floor.setDelegate(resourceResolver);
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * {@link Validator#validate(Source)} calls this method with a {@code null} result, so this override covers both validation entry points.
     * Passing a {@link StreamSource} directly to the delegate would let it choose the parser for the instance document.
     * {@link SecureSAXParserFactory} wraps the stream in a {@link SAXSource} with a secure XML reader to enforce the library's limits on entity
     * expansion and external access. It also supplies a reader for a {@link SAXSource} that has an {@link InputSource} but no reader.
     * </p>
     *
     * <p>
     * The wrapper queries {@value SecureSAXParserFactory#OVERRIDE_DEFAULT_PARSER} only when it needs to create a reader. A caller-supplied reader,
     * a DOM source or a StAX source passes through unchanged. For stream output, the same feature value selects both the reader and the serializer.
     * </p>
     *
     * <p>
     * JAXP requires a non-null result to match the source type. Once the stream becomes a SAX source, the delegate would reject the caller's
     * {@link StreamResult}. We therefore give the delegate a matching {@link SAXResult}. {@link ValidationSerializer} writes the delegate's SAX events
     * to the caller's destination, preserving schema-supplied defaults without parsing the input again.
     * </p>
     *
     * <p>
     * The delegate sees only the {@link SAXResult}, so it cannot check the encoding of the caller's writer. When the encoding is known,
     * {@link ValidationSerializer} checks names and processing instructions before forwarding them to the serializer.
     * </p>
     *
     * <p>
     * The SAX events contain attribute values with character references already expanded. For XML 1.1, the serializer restores references
     * where writing a literal character would produce malformed XML or change the value on reparsing.
     * </p>
     *
     * @throws FactoryConfigurationError            Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service configuration error}
     *                                              or if the implementation is not available or cannot be instantiated.
     * @throws TransformerFactoryConfigurationError Thrown if the serializer factory cannot be instantiated.
     */
    @Override
    public void validate(final Source source, final Result result) throws SAXException, IOException {
        if (!(source instanceof StreamSource) || result == null) {
            delegate.validate(SecureSAXParserFactory.secure(source, this::overrideDefaultParser, null), result);
            return;
        }
        // Check the original pair. The rewrite to SAXSource would otherwise make a SAXResult appear valid.
        if (!(result instanceof StreamResult)) {
            throw new IllegalArgumentException("StreamSource requires a StreamResult or null, got " + result.getClass().getName());
        }
        // Read the feature once so the input reader and output serializer use the same selection throughout this validation.
        final boolean overrideDefaultParser = overrideDefaultParser();
        final Source secured = SecureSAXParserFactory.secure(source, overrideDefaultParser);
        final TransformerFactory factory = overrideDefaultParser ? TransformerFactory.newInstance() : TransformerFactories.newDefaultInstance();
        final StreamResult supplied = callerDestination((StreamResult) result);
        try (OutputStream file = supplied == null ? openFile(SAXSource.sourceToInputSource(secured), result.getSystemId()) : null) {
            final StreamResult destination = file == null ? supplied : new StreamResult(file);
            delegate.validate(secured, new SAXResult(new ValidationSerializer(factory, destination)));
        }
    }
}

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

import static org.apache.commons.xml.secure.AttackTestSupport.inputSource;
import static org.apache.commons.xml.secure.AttackTestSupport.streamSource;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Named.named;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamReader;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.TransformerFactoryConfigurationError;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stax.StAXResult;
import javax.xml.transform.stax.StAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Tests the source and result combinations accepted by {@link Validator#validate(Source, Result)}.
 *
 * <p>
 * {@link SecureValidator} wraps a {@link StreamSource} in a {@link SAXSource} to use a secure reader. Callers must still be able to supply a
 * {@link StreamResult} and receive the XML that the schema validator produces. The default {@code status} attribute distinguishes that output from a
 * copy of the input.
 * </p>
 */
@Tag("schema")
@Tag("trax")
class SecureValidatorResultTest {

    /**
     * Forms of a local file system ID accepted by a stream result.
     */
    private enum LocalFileId {
        /**
         * A file URI with an uppercase scheme.
         */
        UPPERCASE_SCHEME(file -> "FILE:" + file.toUri().getRawPath()),

        /**
         * A file URI with an explicit local host.
         */
        LOCALHOST(file -> "file://localhost" + file.toUri().getRawPath()),

        /**
         * An absolute file name with the platform's path separators.
         */
        PLAIN_PATH(Path::toString),

        /**
         * An absolute URI path with percent-encoded spaces.
         */
        ESCAPED_PATH(file -> file.toUri().getRawPath());

        /**
         * Formats the destination created for this invocation.
         */
        private final Function<Path, String> format;

        /**
         * Defines how to express the destination as a system ID.
         *
         * @param format the conversion from a local path to a system ID.
         */
        LocalFileId(final Function<Path, String> format) {
            this.format = format;
        }
    }

    /**
     * Creates matching JAXP sources and results for the pairing tests.
     *
     * <p>
     * The StAX test opens its own reader or writer after checking for platform support.
     * </p>
     */
    private enum SourceResultPair {
        /**
         * A character stream and a writer.
         */
        STREAM(() -> streamSource(XML), () -> new StreamResult(new StringWriter())),

        /**
         * A SAX input source and a content handler.
         */
        SAX(() -> new SAXSource(inputSource(XML)), () -> new SAXResult(new DefaultHandler())),

        /**
         * A DOM source and result. The test that reuses the source supplies its document.
         */
        DOM(DOMSource::new, DOMResult::new);

        /**
         * Creates a fresh input so another test cannot consume it.
         */
        private final Supplier<Source> source;

        /**
         * Creates a fresh destination compatible with this source type.
         */
        private final Supplier<Result> result;

        /**
         * Associates the factories for a compatible pair.
         *
         * @param source the source factory.
         * @param result the result factory.
         */
        SourceResultPair(final Supplier<Source> source, final Supplier<Result> result) {
            this.source = source;
            this.result = result;
        }
    }

    /**
     * Declares a namespaced root with an unqualified attribute that the validator supplies when omitted.
     */
    private static final String SCHEMA = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' targetNamespace='urn:test'>"
            + "<xs:element name='root'><xs:complexType mixed='true'><xs:attribute name='status' default='validated'/></xs:complexType></xs:element>"
            + "</xs:schema>";

    /**
     * Allows arbitrary child elements and attributes so the writer's encoding is the only constraint on their names.
     */
    private static final String MARKUP_SCHEMA = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='root'/></xs:schema>";

    /**
     * Exercises literal non-ASCII text, escaped markup and a character that requires a surrogate pair in Java.
     */
    private static final String XML = "<t:root xmlns:t='urn:test'>caf\u00e9 &amp; &lt;tea&gt; &#x1F33F;</t:root>";

    /**
     * Expected character data after the parser expands the references in {@link #XML}.
     */
    private static final String TEXT = "caf\u00e9 & <tea> \uD83C\uDF3F";

    /**
     * Checks the root's expanded name, schema default and character data after reparsing the output.
     *
     * <p>
     * Providers can choose different prefixes, character references and XML declarations. Comparing parsed values allows these differences while
     * detecting malformed XML or lost characters.
     * </p>
     *
     * @param output the serialized validation result.
     * @throws Exception Thrown if the result cannot be parsed.
     */
    private static void assertAugmented(final InputSource output) throws Exception {
        final Element root = parseRoot(output);
        assertEquals("urn:test", root.getNamespaceURI());
        assertEquals("root", root.getLocalName());
        assertEquals("validated", root.getAttribute("status"));
        assertEquals(TEXT, root.getTextContent());
    }

    /**
     * Checks that the supplied system ID writes the augmented document to the expected file.
     *
     * @param file     the expected destination in this invocation's temporary directory.
     * @param systemId the file name or URI reference to pass to the validator.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    private static void assertFileOutput(final Path file, final String systemId) throws Exception {
        newValidator().validate(streamSource(XML), new StreamResult(systemId));
        assertAugmented(new InputSource(file.toUri().toString()));
    }

    /**
     * Records which factories the validator looks up through the thread context class loader.
     *
     * @param validator The validator under test.
     * @param source A stream source or a SAX source without a reader.
     * @param result The matching destination, or {@code null} to exercise {@link Validator#validate(Source)}.
     * @param pluggable Whether the validator should use provider discovery.
     * @throws Exception If validation fails.
     */
    private static void assertProviderSelection(final Validator validator, final Source source, final Result result, final boolean pluggable) throws Exception {
        final Set<String> lookups = new HashSet<>();
        final Thread thread = Thread.currentThread();
        final ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(new ClassLoader(original) {
            @Override
            public Enumeration<URL> getResources(final String name) throws IOException {
                lookups.add(name);
                return super.getResources(name);
            }
        });
        try {
            if (result == null) {
                validator.validate(source);
            } else {
                validator.validate(source, result);
            }
        } finally {
            thread.setContextClassLoader(original);
        }
        assertEquals(pluggable, lookups.contains("META-INF/services/" + SAXParserFactory.class.getName()), "SAX parser lookup");
        assertEquals(pluggable && result instanceof StreamResult, lookups.contains("META-INF/services/" + TransformerFactory.class.getName()),
                "Serializer lookup");
    }

    /**
     * Reuses one validator to write the same document to a writer, a byte stream and a file.
     *
     * @param input     a supplier of fresh sources because each validation consumes its input.
     * @param directory the temporary directory for the file destination.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    private static void assertStreamOutputs(final Supplier<StreamSource> input, final Path directory) throws Exception {
        final Validator validator = newValidator();
        final StringWriter writer = new StringWriter();
        validator.validate(input.get(), new StreamResult(writer));
        assertAugmented(new InputSource(new StringReader(writer.toString())));

        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        validator.validate(input.get(), new StreamResult(bytes));
        assertAugmented(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));

        final Path file = directory.resolve("validation result.xml");
        validator.validate(input.get(), new StreamResult(file.toFile()));
        assertAugmented(new InputSource(file.toUri().toString()));
    }

    /**
     * Verifies that the document passes validation without output and that the serialization error identifies the writer's encoding.
     *
     * @param validator the validator to reuse for both calls.
     * @param xml the input document.
     * @param charset the encoding that cannot represent the markup.
     * @throws Exception Thrown if validation without output or writer cleanup fails.
     */
    private static void assertUnencodableMarkup(final Validator validator, final String xml, final Charset charset) throws Exception {
        validator.validate(streamSource(xml));
        try (OutputStreamWriter writer = new OutputStreamWriter(new ByteArrayOutputStream(), charset)) {
            final SAXException failure = assertThrows(SAXException.class, () -> validator.validate(streamSource(xml), new StreamResult(writer)));
            assertTrue(failure.getMessage().contains(charset.name()), failure.getMessage());
        }
    }

    /**
     * Formats a local file URL with an absolute or relative path.
     *
     * @param file the file in the temporary directory.
     * @param relative whether to use an opaque URL relative to the working directory.
     * @return the file URL without a query or fragment.
     * @throws URISyntaxException Thrown if the relative path cannot be encoded.
     */
    private static String fileUrl(final Path file, final boolean relative) throws URISyntaxException {
        return relative ? "file:" + relativeFileName(file, true) : file.toUri().toASCIIString();
    }

    /**
     * Supplies file URLs that cannot be passed directly to {@link Paths#get(URI)}.
     *
     * @return whether the path is relative and the suffix to append to the URL.
     */
    static Stream<Arguments> localFileSourceUrls() {
        return Stream.of(Arguments.of(false, "?v=1"), Arguments.of(false, "#part"), Arguments.of(false, "?v=1#part"),
                Arguments.of(true, ""), Arguments.of(true, "?v=1"), Arguments.of(true, "#part"), Arguments.of(true, "?v=1#part"));
    }

    /**
     * Supplies every incompatible combination of stream, SAX and DOM sources and results.
     *
     * @return the source and result types for each of the six ordered pairs.
     */
    static Stream<Arguments> mismatchedResults() {
        return Stream.of(SourceResultPair.values()).flatMap(source -> Stream.of(SourceResultPair.values())
                .filter(result -> result != source).map(result -> Arguments.of(source, result)));
    }

    /**
     * Pairs each non-StAX type with both a StAX source and a StAX result.
     *
     * @return the non-StAX type and whether StAX supplies the source.
     */
    static Stream<Arguments> mismatchedStaxResults() {
        return Stream.of(SourceResultPair.values()).flatMap(pair -> Stream.of(
                Arguments.of(pair, named("StAX source", true)), Arguments.of(pair, named("StAX result", false))));
    }

    /**
     * Creates a secure validator for the shared schema.
     *
     * @return a fresh validator that supplies the default {@code status} attribute.
     * @throws SAXException Thrown if the schema cannot be compiled.
     */
    private static Validator newValidator() throws SAXException {
        return newValidator(SCHEMA);
    }

    /**
     * Creates a secure validator for the supplied schema.
     *
     * @param schema the XML Schema document.
     * @return a fresh validator.
     * @throws SAXException Thrown if the schema cannot be compiled.
     */
    private static Validator newValidator(final String schema) throws SAXException {
        return SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(schema)).newValidator();
    }

    /**
     * Parses the serialized XML with namespace awareness so tests can inspect qualified names and prefix bindings.
     *
     * @param input the document to parse.
     * @return the document element.
     * @throws Exception Thrown if parser creation or parsing fails.
     */
    private static Element parseRoot(final InputSource input) throws Exception {
        return SecureDocumentBuilderFactory.newNSDocumentBuilder().parse(input).getDocumentElement();
    }

    /**
     * Expresses a file name relative to the working directory.
     *
     * @param file    the file in the temporary directory.
     * @param escaped whether to percent-encode the path as a URI reference.
     * @return the relative file name or URI reference.
     * @throws URISyntaxException Thrown if the path cannot be encoded.
     */
    private static String relativeFileName(final Path file, final boolean escaped) throws URISyntaxException {
        final Path base = Paths.get("").toAbsolutePath();
        assumeTrue(base.getRoot().equals(file.getRoot()), "A relative path requires the same drive");
        final String relative = base.relativize(file).toString();
        return escaped ? new URI(null, null, relative.replace('\\', '/'), null).toString() : relative;
    }

    /**
     * Isolates each place where a non-ASCII character must be written literally, including a prefix used only in a namespace declaration.
     *
     * @return XML 1.0 and 1.1 documents whose markup cannot be encoded in US-ASCII.
     */
    static Stream<String> unencodableMarkup() {
        return Stream.of("1.0", "1.1").flatMap(version -> Stream.of(
                "<root><caf\u00e9/></root>",
                "<root caf\u00e9='value'/>",
                "<root xmlns:caf\u00e9='urn:test'/>",
                "<root><?caf\u00e9?></root>",
                "<?format caf\u00e9?><root/>")
                .map(xml -> "<?xml version='" + version + "'?>" + xml));
    }

    /**
     * Supplies the writer encodings to test on this platform.
     *
     * <p>
     * Android has no JDK serializer to fall back on for encodings that Xalan cannot handle.
     * </p>
     *
     * @return the encodings to test, limited to UTF-8 and UTF-16 on Android.
     */
    static Stream<Charset> writerEncodings() {
        final Stream<Charset> common = Stream.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16);
        return AttackTestSupport.IS_ANDROID ? common
                : Stream.concat(common, Stream.of(StandardCharsets.UTF_16LE, StandardCharsets.ISO_8859_1, StandardCharsets.US_ASCII));
    }

    /**
     * Verifies that neither form of validation without output reuses a previous writer and that {@link Validator#reset()} permits a new destination.
     *
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void acceptsNullResultsAndReusesValidatorAfterReset() throws Exception {
        final Validator validator = newValidator();
        final StringWriter first = new StringWriter();
        validator.validate(streamSource(XML), new StreamResult(first));
        final String saved = first.toString();
        validator.validate(streamSource(XML), null);
        validator.validate(streamSource(XML));
        validator.reset();
        final StringWriter second = new StringWriter();
        validator.validate(streamSource(XML), new StreamResult(second));
        assertEquals(saved, first.toString());
        assertAugmented(new InputSource(new StringReader(second.toString())));
    }

    /**
     * Checks markup with Java 8's optional X11 compound text encoding.
     *
     * <p>
     * Its encoder rejects a string-backed character buffer even for ASCII names. Given an array-backed buffer, it can silently substitute
     * question marks for a supplementary character. Verify both a representable instruction and one that would lose data.
     * </p>
     *
     * @throws Exception Thrown if validation, serialization or reparsing fails.
     */
    @Test
    void checksCompoundTextMarkup() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no JDK serializer for X11 compound text output");
        assumeTrue(Charset.isSupported("x-COMPOUND_TEXT"));
        final Charset charset = Charset.forName("x-COMPOUND_TEXT");
        final Validator validator = newValidator(MARKUP_SCHEMA);
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (OutputStreamWriter writer = new OutputStreamWriter(output, charset)) {
            validator.validate(streamSource("<root><?format caf\u00e9?></root>"), new StreamResult(writer));
        }
        final Element root = parseRoot(inputSource(new String(output.toByteArray(), charset)));
        assertEquals("caf\u00e9", root.getFirstChild().getNodeValue());
        assertUnencodableMarkup(validator, "<root><?format \uD83C\uDF3F?></root>", charset);
    }

    /**
     * Checks that a failed validation leaves the output file available for deletion and reuse.
     *
     * <p>
     * Deleting the partial output also catches an unclosed stream on file systems that prevent deletion of open files.
     * </p>
     *
     * @param directory the temporary directory for the partial and replacement output.
     * @throws Exception Thrown if file cleanup, the subsequent validation or reparsing fails.
     */
    @Test
    void closesFileAfterValidationFailure(@TempDir final Path directory) throws Exception {
        final Validator validator = newValidator();
        final Path file = directory.resolve("failed.xml");
        final StreamResult result = new StreamResult(file.toString());
        assertThrows(SAXException.class, () -> validator.validate(streamSource("<root xmlns='urn:test'>"), result));
        Files.delete(file);
        validator.validate(streamSource(XML), result);
        assertAugmented(new InputSource(file.toUri().toString()));
    }

    /**
     * Verifies that a blocked external entity contributes no text while the surrounding text and schema default survive serialization.
     *
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void doesNotExposeExternalEntityInOutput() throws Exception {
        final String xml = "<!DOCTYPE root [<!ENTITY ref SYSTEM '" + AttackTestSupport.resourceUrl("referenced.txt") + "'>]>"
                + "<root xmlns='urn:test'>before&ref;after</root>";
        final StringWriter writer = new StringWriter();
        newValidator().validate(streamSource(xml), new StreamResult(writer));
        final InputSource output = new InputSource(new StringReader(writer.toString()));
        final Element root = parseRoot(output);
        assertEquals("beforeafter", root.getTextContent());
        assertEquals("validated", root.getAttribute("status"));
    }

    /**
     * Verifies that caller-supplied destinations take precedence over the result's system ID and stay open on both success and failure.
     *
     * @param directory the temporary directory where an unintended file write would appear.
     * @throws Exception Thrown if the initial validations or reparsing fail.
     */
    @Test
    void keepsCallerDestinationsOpenAndPrefersThemToSystemId(@TempDir final Path directory) throws Exception {
        final Validator validator = newValidator();
        final Path unused = directory.resolve("unused.xml");
        final StringWriter writer = new StringWriter() {
            @Override
            public void close() {
                fail("Validator closed the caller's writer");
            }
        };
        final StreamResult writerResult = new StreamResult(writer);
        writerResult.setSystemId(unused.toFile());
        validator.validate(streamSource(XML), writerResult);
        assertAugmented(new InputSource(new StringReader(writer.toString())));

        final ByteArrayOutputStream bytes = new ByteArrayOutputStream() {
            @Override
            public void close() {
                fail("Validator closed the caller's output stream");
            }
        };
        final StreamResult byteResult = new StreamResult(bytes);
        byteResult.setSystemId(unused.toFile());
        validator.validate(streamSource(XML), byteResult);
        assertAugmented(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));

        final String malformed = "<root xmlns='urn:test'>unfinished";
        assertThrows(SAXException.class, () -> validator.validate(streamSource(malformed), writerResult));
        assertThrows(SAXException.class, () -> validator.validate(streamSource(malformed), byteResult));
        assertFalse(Files.exists(unused));
    }

    /**
     * Checks that requesting output keeps external schema resolution blocked when the caller's resolver returns {@code null}.
     *
     * <p>
     * The schema named by {@code xsi:noNamespaceSchemaLocation} would supply a default attribute containing a marker. Validation must fail and the marker
     * must be absent from any partial output.
     * </p>
     *
     * @throws Exception Thrown if the validator cannot be created.
     */
    @Test
    void keepsSchemaResolutionRestrictedWhenWritingOutput() throws Exception {
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema().newValidator();
        validator.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        validator.setResourceResolver((type, namespace, publicId, systemId, base) -> null);
        final StringWriter output = new StringWriter();
        assertThrows(SAXException.class,
                () -> validator.validate(AttackTestSupport.resourceSource("schema-location-instance.xml"), new StreamResult(output)));
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER));
    }

    /**
     * Checks that the validator obtains the caller's output stream or writer only once.
     *
     * <p>
     * A custom {@link StreamResult} may open a resource on each call. The test rejects a second request even if the serializer consults its result
     * repeatedly.
     * </p>
     *
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void obtainsEachCallerDestinationOnce() throws Exception {
        final Validator validator = newValidator();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        validator.validate(streamSource(XML), new StreamResult() {
            private boolean opened;

            @Override
            public OutputStream getOutputStream() {
                assertFalse(opened, "Requested a second output stream");
                opened = true;
                return bytes;
            }
        });
        assertAugmented(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));

        final StringWriter writer = new StringWriter();
        validator.validate(streamSource(XML), new StreamResult() {
            private boolean opened;

            @Override
            public Writer getWriter() {
                assertFalse(opened, "Requested a second writer");
                opened = true;
                return writer;
            }
        });
        assertAugmented(new InputSource(new StringReader(writer.toString())));
    }

    /**
     * Verifies that writing to a file never requests the input stream or reader a second time.
     *
     * <p>
     * Asking a lazy {@link StreamSource} for its input again can open a second resource that the parser never consumes or closes.
     * </p>
     *
     * @param directory the temporary directory for the output file.
     * @throws Exception Thrown if validation, reparsing or file cleanup fails.
     */
    @Test
    void obtainsEachSourceOnceWhenWritingToAFile(@TempDir final Path directory) throws Exception {
        final Validator validator = newValidator();
        final Path file = directory.resolve("result.xml");
        validator.validate(new StreamSource() {
            private boolean opened;

            @Override
            public InputStream getInputStream() {
                assertFalse(opened, "Requested a second input stream");
                opened = true;
                return new ByteArrayInputStream(XML.getBytes(StandardCharsets.UTF_8));
            }
        }, new StreamResult(file.toFile()));
        assertAugmented(new InputSource(file.toUri().toString()));
        Files.delete(file);

        validator.validate(new StreamSource() {
            private boolean opened;

            @Override
            public Reader getReader() {
                assertFalse(opened, "Requested a second reader");
                opened = true;
                return new StringReader(XML);
            }
        }, new StreamResult(file.toFile()));
        assertAugmented(new InputSource(file.toUri().toString()));
    }

    /**
     * Verifies that validating a DOM source still adds the schema's default attribute to the DOM result.
     *
     * @throws Exception Thrown if input parsing or DOM validation fails.
     */
    @Test
    void preservesDomResult() throws Exception {
        final DOMSource source = new DOMSource(SecureDocumentBuilderFactory.newNSDocumentBuilder().parse(new InputSource(new StringReader(XML))));
        final DOMResult result = new DOMResult();
        newValidator().validate(source, result);
        assertEquals("validated", result.getNode().getFirstChild().getAttributes().getNamedItem("status").getNodeValue());
    }

    /**
     * Verifies that a supplementary character supplied as an explicit attribute value takes precedence over the schema default.
     *
     * <p>
     * Parsing the writer's text as UTF-8 bytes catches a conflicting encoding declaration and invalid references to individual surrogate halves.
     * </p>
     *
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void preservesExplicitAttributeAndWriterEncoding() throws Exception {
        final String xml = "<root xmlns='urn:test' status='&#x1F33F;'/>";
        final StringWriter output = new StringWriter();
        newValidator().validate(streamSource(xml), new StreamResult(output));
        // Check the declaration against the actual bytes, too. A Reader would ignore the declared encoding.
        final Element root = parseRoot(new InputSource(new ByteArrayInputStream(output.toString().getBytes(StandardCharsets.UTF_8))));
        assertEquals("\uD83C\uDF3F", root.getAttribute("status"));
    }

    /**
     * Checks that a Latin-1 writer preserves accented names and processing instructions alongside characters that require references.
     *
     * <p>
     * The euro sign is outside Latin-1. Reparsing the bytes verifies that references preserve its value in both text and an attribute.
     * </p>
     *
     * @param version the input XML version.
     * @throws Exception Thrown if validation, writing or reparsing fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1.0", "1.1"})
    void preservesMarkupAndEscapesUnencodableValues(final String version) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no JDK serializer for Latin-1 output");
        final String xml = "<?xml version='" + version + "'?><root xmlns:pr\u00e9='urn:test'>"
                + "<pr\u00e9:caf\u00e9 th\u00e9='\u20ac'>\u20ac<?caf\u00e9 th\u00e9?></pr\u00e9:caf\u00e9></root>";
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStreamWriter writer = new OutputStreamWriter(bytes, StandardCharsets.ISO_8859_1)) {
            newValidator(MARKUP_SCHEMA).validate(streamSource(xml), new StreamResult(writer));
        }
        final Element root = parseRoot(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals("urn:test", root.lookupNamespaceURI("pr\u00e9"));
        final Element child = (Element) root.getFirstChild();
        assertEquals("urn:test", child.getNamespaceURI());
        assertEquals("caf\u00e9", child.getLocalName());
        assertEquals("\u20ac", child.getAttribute("th\u00e9"));
        assertEquals("\u20ac", child.getTextContent());
        assertEquals("caf\u00e9", child.getLastChild().getNodeName());
        assertEquals("th\u00e9", child.getLastChild().getNodeValue());
    }

    /**
     * Checks that the serializer retains an input namespace binding used only by a default {@code xs:QName} value.
     *
     * <p>
     * No element or attribute name uses {@code p}. Revalidating the output checks that the schema can still resolve {@code p:yes} after the validator
     * supplies the attribute.
     * </p>
     *
     * @throws Exception Thrown if schema compilation, parsing or either validation fails.
     */
    @Test
    void preservesPrefixUsedOnlyInDefaultQNameValue() throws Exception {
        final String schema = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' xmlns:p='urn:option'>"
                + "<xs:element name='root'><xs:complexType><xs:attribute name='choice' type='xs:QName' default='p:yes'/></xs:complexType></xs:element>"
                + "</xs:schema>";
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(schema)).newValidator();
        final StringWriter output = new StringWriter();
        validator.validate(streamSource("<root xmlns:p='urn:option'/>"), new StreamResult(output));
        final Element root = parseRoot(new InputSource(new StringReader(output.toString())));
        assertEquals("p:yes", root.getAttribute("choice"));
        assertEquals("urn:option", root.lookupNamespaceURI("p"));
        validator.validate(streamSource(output.toString()));
    }

    /**
     * Checks that ordinary line breaks and the literal text {@code &#xD;} survive in a processing instruction.
     *
     * <p>
     * Both XML versions normalize literal CR and CRLF to LF before reporting the instruction. XML 1.1 also normalizes NEL and LINE SEPARATOR,
     * which must survive unchanged in XML 1.0. Only the references in the attribute and element text become carriage returns, which the serializer
     * can preserve there with character references.
     * </p>
     *
     * @param version the XML version of the document.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1.0", "1.1"})
    void preservesProcessingInstructionLineBreaks(final String version) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID && "1.1".equals(version), "Expat does not support XML 1.1");
        final String xml = "<?xml version='" + version + "'?><root xmlns='urn:test' status='a&#xD;b'>a&#xD;b<?test a\rb\r\nc\nd\u0085\u2028e&#xD;?></root>";
        final StringWriter output = new StringWriter();
        newValidator().validate(streamSource(xml), new StreamResult(output));
        final Element root = parseRoot(inputSource(output.toString()));
        assertEquals("a\rb", root.getAttribute("status"));
        assertEquals("a\rb", root.getTextContent());
        final String separators = "1.0".equals(version) ? "\u0085\u2028" : "\n\n";
        assertEquals("a\nb\nc\nd" + separators + "e&#xD;", root.getLastChild().getNodeValue());
    }

    /**
     * Checks that schema-supplied attributes keep their namespace across nested elements and siblings.
     *
     * <p>
     * The default namespace applies only to elements. A qualified attribute needs a nonempty prefix, even when the validator supplies only its namespace
     * URI and local name. The input reserves {@code ns0} and rebinds {@code t} in a descendant to expose prefix collisions and bindings that escape their
     * scope.
     * </p>
     *
     * @throws Exception Thrown if schema compilation, parsing or either validation fails.
     */
    @Test
    void preservesQualifiedDefaultsAcrossNamespaceChanges() throws Exception {
        final String schema = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' targetNamespace='urn:test' xmlns:t='urn:test'"
                + " attributeFormDefault='qualified'>"
                + "<xs:element name='root'><xs:complexType><xs:sequence><xs:element ref='t:root' minOccurs='0' maxOccurs='unbounded'/></xs:sequence>"
                + "<xs:attribute name='status' default='validated'/><xs:attribute name='other' default='also'/></xs:complexType></xs:element></xs:schema>";
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(schema)).newValidator();
        final String xml = "<root xmlns='urn:test' xmlns:ns0='urn:other'><root xmlns:t='urn:test' t:status='explicit'>"
                + "<root xmlns:t='urn:other'/></root><root/></root>";
        final StringWriter output = new StringWriter();
        validator.validate(streamSource(xml), new StreamResult(output));
        final Element root = parseRoot(new InputSource(new StringReader(output.toString())));
        assertEquals("urn:other", root.lookupNamespaceURI("ns0"));
        assertEquals("validated", root.getAttributeNS("urn:test", "status"));
        assertEquals("also", root.getAttributeNS("urn:test", "other"));
        final Element child = (Element) root.getFirstChild();
        assertEquals("explicit", child.getAttributeNS("urn:test", "status"));
        assertEquals("validated", ((Element) child.getFirstChild()).getAttributeNS("urn:test", "status"));
        assertEquals("validated", ((Element) root.getLastChild()).getAttributeNS("urn:test", "status"));
        validator.validate(streamSource(output.toString()));
    }

    /**
     * Checks that the caller's SAX handler receives the same character data whether the caller or the validator supplies the XML reader.
     *
     * @param callerSuppliesReader whether the caller provides the XML reader in the SAX source.
     * @throws Exception Thrown if reader creation or validation fails.
     */
    @ParameterizedTest(name = "caller supplies XML reader = {0}")
    @ValueSource(booleans = {false, true})
    void preservesSaxResultWithAndWithoutCallerReader(final boolean callerSuppliesReader) throws Exception {
        final SAXSource source = new SAXSource(inputSource(XML));
        if (callerSuppliesReader) {
            source.setXMLReader(SecureSAXParserFactory.newNSXMLReader());
        }
        final StringBuilder text = new StringBuilder();
        newValidator().validate(source, new SAXResult(AttackTestSupport.capturingHandler(text)));
        assertEquals(TEXT, text.toString());
    }

    /**
     * Verifies that a matching StAX source and result still deliver the element text to the caller's XML stream writer.
     *
     * @throws Exception Thrown if StAX processing or reparsing fails.
     */
    @Test
    void preservesStaxResult() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no StAX provider");
        // Xerces 2.12.2 cannot serialize a schema-defaulted attribute to StAX. Use an element-only schema for this pass-through check.
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(streamSource(AttackTestSupport.BENIGN_SCHEMA)).newValidator();
        final XMLStreamReader reader = SecureXMLInputFactory.newFactory().createXMLStreamReader(new StringReader(AttackTestSupport.xmlBody("text")));
        final StringWriter output = new StringWriter();
        final XMLStreamWriter writer = XMLOutputFactory.newInstance().createXMLStreamWriter(output);
        try {
            validator.validate(new StAXSource(reader), new StAXResult(writer));
        } finally {
            reader.close();
            writer.close();
        }
        final Element root = parseRoot(new InputSource(new StringReader(output.toString())));
        assertEquals("text", root.getTextContent());
    }

    /**
     * Checks that the serialized bytes can be read back using the encoding declared in the XML or detected by the parser.
     *
     * <p>
     * The sample includes a supplementary character that ASCII and Latin-1 cannot encode. An XML character reference lets it survive the round trip.
     * </p>
     *
     * @param charset the encoding used by the output writer.
     * @throws Exception Thrown if validation, writing or reparsing fails.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("writerEncodings")
    void preservesWriterEncodings(final Charset charset) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStreamWriter writer = new OutputStreamWriter(bytes, charset)) {
            newValidator().validate(streamSource(XML), new StreamResult(writer));
        }
        assertAugmented(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));
    }

    /**
     * Checks XML 1.1 attribute values across byte streams and encoded writers. The sample covers the boundaries of the restricted
     * character ranges, both additional line breaks, ordinary whitespace, a literal reference and a supplementary character.
     * Reparsing the bytes also checks that the XML declaration matches the writer's encoding.
     *
     * @param charset the output writer's encoding, or {@code null} to write directly to a byte stream.
     * @throws Exception Thrown if validation, writing or reparsing fails.
     */
    @ParameterizedTest
    @NullSource
    @MethodSource("writerEncodings")
    void preservesXml11AttributeValues(final Charset charset) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Expat does not support XML 1.1");
        final String xml = "<?xml version='1.1'?><root xmlns='urn:test' status='a&#x1;&#x8;&#xB;&#xC;&#xE;&#x1F;"
                + "&#x7F;&#x84;&#x85;&#x86;&#x9F;&#x2028;&#x9;&#xA;&#xD;&amp;#x80;&#x1F33F;z'/>";
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (charset == null) {
            newValidator().validate(streamSource(xml), new StreamResult(bytes));
        } else {
            try (OutputStreamWriter writer = new OutputStreamWriter(bytes, charset)) {
                newValidator().validate(streamSource(xml), new StreamResult(writer));
            }
        }
        final Element root = parseRoot(new InputSource(new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals(parseRoot(inputSource(xml)).getAttribute("status"), root.getAttribute("status"));
    }

    /**
     * Checks that XML 1.1 output preserves restricted characters, line breaks and processing instructions.
     *
     * <p>
     * Xerces may signal {@code startDocument} before it knows the XML version. The reference {@code &#x1;} requires XML 1.1, so reparsing exposes a
     * premature XML 1.0 declaration. An optional processing instruction exercises the case where serialization starts before the root element.
     * In an attribute, a literal U+0080 is illegal and literal U+0085 and U+2028 are normalized to spaces on reparsing.
     * </p>
     *
     * @param prolog the processing instruction before the root, or an empty string to start with the root.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @ParameterizedTest(name = "prolog = \"{0}\"")
    @ValueSource(strings = {"", "<?test before?>"})
    void preservesXml11CharactersAndProcessingInstructions(final String prolog) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Expat does not support XML 1.1");
        final String xml = "<?xml version='1.1'?>" + prolog + "<root xmlns='urn:test' status='&#x80;&#x85;&#x2028;'>&#x1;<?test inside &#x85;?></root>";
        final StringWriter output = new StringWriter();
        newValidator().validate(streamSource(xml), new StreamResult(output));
        final Element root = parseRoot(new InputSource(new ByteArrayInputStream(output.toString().getBytes(StandardCharsets.UTF_8))));
        assertEquals("1.1", root.getOwnerDocument().getXmlVersion());
        assertEquals("\u0080\u0085\u2028", root.getAttribute("status"));
        assertEquals("\u0001", root.getTextContent());
        assertEquals("inside &#x85;", root.getLastChild().getNodeValue());
        if (!prolog.isEmpty()) {
            assertEquals("before", root.getPreviousSibling().getNodeValue());
        }
    }

    /**
     * Checks that XML 1.1 character references survive in an attribute supplied by the validator, even when the input has no attributes.
     * Reading the file immediately also checks that the serializer flushed its UTF-8 output.
     *
     * @param directory the directory for the validation result.
     * @throws Exception Thrown if compilation, validation or reparsing fails.
     */
    @Test
    void preservesXml11DefaultAttributeInFile(@TempDir final Path directory) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Expat does not support XML 1.1");
        final String schema = SCHEMA.replace("validated", "&#x80;&#x85;&#x2028;");
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(schema)).newValidator();
        final Path file = directory.resolve("xml11.xml");
        validator.validate(streamSource("<?xml version='1.1'?><root xmlns='urn:test'>caf\u00e9</root>"), new StreamResult(file.toFile()));
        final Element root = parseRoot(new InputSource(file.toUri().toString()));
        assertEquals("\u0080\u0085\u2028", root.getAttribute("status"));
        assertEquals("caf\u00e9", root.getTextContent());
    }

    /**
     * Verifies that the caller receives the original {@link IOException} instance when reading the input fails.
     *
     * @throws Exception Thrown if the validator cannot be created.
     */
    @Test
    void propagatesInputFailures() throws Exception {
        final Validator validator = newValidator();
        final IOException failure = new IOException("input");
        final InputStream input = new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        };
        assertSame(failure, assertThrows(IOException.class, () -> validator.validate(new StreamSource(input), new StreamResult(new StringWriter()))));
    }

    /**
     * Checks that using a directory as the output file reports an {@link IOException}.
     *
     * @param directory an existing directory used as an invalid file destination.
     * @throws Exception Thrown if the validator cannot be created.
     */
    @Test
    void propagatesOutputFileFailures(@TempDir final Path directory) throws Exception {
        final Validator validator = newValidator();
        final StreamResult result = new StreamResult(directory.toFile());
        assertThrows(IOException.class, () -> validator.validate(streamSource(XML), result));
    }

    /**
     * Checks that the SAX serializer reports a write failure through {@link SAXException} even though the input satisfies the schema.
     *
     * @throws Exception Thrown if the validator cannot be created.
     */
    @Test
    void propagatesSerializationFailures() throws Exception {
        final Validator validator = newValidator();
        final OutputStream output = new OutputStream() {
            @Override
            public void write(final int value) throws IOException {
                throw new IOException("output");
            }
        };
        assertThrows(SAXException.class, () -> validator.validate(streamSource(XML), new StreamResult(output)));
    }

    /**
     * Checks that a result with no destination is rejected while the original source is still available for validation.
     *
     * @throws Exception Thrown if the validator cannot be created or the reused source fails validation.
     */
    @Test
    void rejectsEmptyStreamResultBeforeParsing() throws Exception {
        final Validator validator = newValidator();
        final StreamSource source = streamSource(XML);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(source, new StreamResult()));
        validator.validate(source);
    }

    /**
     * Checks that validation rejects an attempt to overwrite the input file before the output stream can truncate it.
     *
     * <p>
     * The second validation supplies a reader with the same system ID. The reader supplies the document, so the file can safely receive the output.
     * </p>
     *
     * @param directory the temporary directory for the shared file.
     * @throws Exception Thrown if file access, validation of the reader or reparsing fails.
     */
    @Test
    void rejectsInputFileAsOutputBeforeTruncatingIt(@TempDir final Path directory) throws Exception {
        final Validator validator = newValidator();
        final Path input = Files.write(directory.resolve("input file.xml"), XML.getBytes(StandardCharsets.UTF_8));
        final StreamResult destination = new StreamResult(input.toFile());
        assertThrows(IllegalArgumentException.class, () -> validator.validate(new StreamSource(input.toFile()), destination));
        assertEquals(XML, new String(Files.readAllBytes(input), StandardCharsets.UTF_8));
        // An explicit reader makes the input's system ID a base URI only.
        final StreamSource fromReader = streamSource(XML);
        fromReader.setSystemId(input.toFile());
        validator.validate(fromReader, destination);
        assertAugmented(new InputSource(input.toUri().toString()));
    }

    /**
     * Checks that the validator opens a separate existing file and rejects the input file before the reader runs.
     *
     * <p>
     * Exercise the comparison directly even on Windows, where the JDK file URL handler includes the query in the file name.
     * The input file name includes a literal {@code #} and {@code %20} so stripping a fragment after decoding or decoding twice would identify
     * a different file.
     * </p>
     *
     * @param relative  whether to use an opaque {@code file:} URI relative to the working directory.
     * @param suffix    the optional query and fragment to append to the URL.
     * @param directory the temporary directory for the input and output files.
     * @throws Exception Thrown if file access, URI construction or validator creation fails.
     */
    @ParameterizedTest(name = "relative file URL = {0}, suffix = {1}")
    @MethodSource("localFileSourceUrls")
    void rejectsInputFileUrlsAsOutput(final boolean relative, final String suffix, @TempDir final Path directory) throws Exception {
        final byte[] original = XML.getBytes(StandardCharsets.UTF_8);
        final Path input = Files.write(directory.resolve("input + # %20.xml"), original);
        final String systemId = fileUrl(input, relative) + suffix;
        final Path output = Files.createFile(directory.resolve("result.xml"));
        try (OutputStream stream = SecureValidator.openFile(new InputSource(systemId), output.toUri().toString())) {
            stream.write(original);
        }
        assertArrayEquals(original, Files.readAllBytes(output));

        final Validator validator = newValidator();
        final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> validator.validate(new StreamSource(systemId), new StreamResult(input.toFile())));
        assertEquals("StreamResult would overwrite the input file", failure.getMessage());
        assertArrayEquals(original, Files.readAllBytes(input));
    }

    /**
     * Checks that accepting additional input URL forms does not cause the validator to reinterpret a result system ID and truncate a file.
     *
     * @param relative whether to use an opaque file URL.
     * @param suffix the query or fragment on a hierarchical file URL.
     * @param directory the temporary directory for the output file.
     * @throws Exception Thrown if file access, URI construction or validator creation fails.
     */
    @ParameterizedTest
    @CsvSource({"false, ?v=1", "false, #part", "true, ''"})
    void rejectsInvalidFileResultUrls(final boolean relative, final String suffix, @TempDir final Path directory) throws Exception {
        final byte[] original = XML.getBytes(StandardCharsets.UTF_8);
        final Path output = Files.write(directory.resolve("existing.xml"), original);
        final String systemId = fileUrl(output, relative) + suffix;
        final Validator validator = newValidator();
        assertThrows(IllegalArgumentException.class, () -> validator.validate(streamSource(XML), new StreamResult(systemId)));
        assertArrayEquals(original, Files.readAllBytes(output));
    }

    /**
     * Checks that the same validator can produce augmented output after both a parsing failure and a schema violation.
     *
     * @throws Exception Thrown if validator setup, the subsequent validation or reparsing fails.
     */
    @Test
    void rejectsMalformedAndInvalidDocuments() throws Exception {
        final Validator validator = newValidator();
        validator.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        assertThrows(SAXException.class, () -> validator.validate(streamSource("<root xmlns='urn:test'>"), new StreamResult(new StringWriter())));
        assertThrows(SAXParseException.class, () -> validator.validate(streamSource("<wrong/>"), new StreamResult(new StringWriter())));
        final StringWriter writer = new StringWriter();
        validator.validate(streamSource(XML), new StreamResult(writer));
        assertAugmented(new InputSource(new StringReader(writer.toString())));
    }

    /**
     * Checks that incompatible stream, SAX and DOM pairs are rejected before their sources are consumed.
     *
     * <p>
     * Converting a {@link StreamSource} to a {@link SAXSource} internally must never make a caller's {@link SAXResult} valid for that stream. Reusing
     * the same source with its matching result checks that the rejected call left it available.
     * </p>
     *
     * @param sourceType the type of source to use for both validations.
     * @param resultType the incompatible result type to try first.
     * @throws Exception Thrown if source preparation or validation of a matching pair fails.
     */
    @ParameterizedTest(name = "{0} source to {1} result")
    @MethodSource("mismatchedResults")
    void rejectsMismatchedResultsBeforeParsing(final SourceResultPair sourceType, final SourceResultPair resultType) throws Exception {
        final Validator validator = newValidator();
        final Source source = sourceType.source.get();
        if (source instanceof DOMSource) {
            ((DOMSource) source).setNode(SecureDocumentBuilderFactory.newNSDocumentBuilder().parse(inputSource(XML)));
        }
        final Result incompatible = resultType.result.get();
        assertThrows(IllegalArgumentException.class, () -> validator.validate(source, incompatible));
        validator.validate(source, sourceType.result.get());
    }

    /**
     * Checks both directions of the JAXP pairing rule when a StAX source or result is combined with a stream, SAX or DOM counterpart.
     *
     * @param other      the non-StAX type to pair with StAX.
     * @param staxSource whether the input is a StAX source.
     * @throws Exception Thrown if validator setup, StAX stream creation or cleanup fails.
     */
    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("mismatchedStaxResults")
    void rejectsMismatchedStaxResults(final SourceResultPair other, final boolean staxSource) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no StAX provider");
        final Validator validator = newValidator();
        if (staxSource) {
            final XMLStreamReader reader = SecureXMLInputFactory.newFactory().createXMLStreamReader(new StringReader(XML));
            try {
                final StAXSource source = new StAXSource(reader);
                final Result result = other.result.get();
                assertThrows(IllegalArgumentException.class, () -> validator.validate(source, result));
            } finally {
                reader.close();
            }
        } else {
            final Source source = other.source.get();
            final XMLStreamWriter writer = XMLOutputFactory.newInstance().createXMLStreamWriter(new StringWriter());
            try {
                final StAXResult result = new StAXResult(writer);
                assertThrows(IllegalArgumentException.class, () -> validator.validate(source, result));
            } finally {
                writer.close();
            }
        }
    }

    /**
     * Checks that a non-file system ID requires an explicit output destination.
     *
     * <p>
     * Some serializers interpret a bare URN as a local file name. Supplying a writer lets the caller retain that URN as an identifier.
     * </p>
     *
     * @throws Exception Thrown if validation with the supplied writer or reparsing fails.
     */
    @Test
    void rejectsNonFileResultWithoutStream() throws Exception {
        final Validator validator = newValidator();
        final StreamResult result = new StreamResult("urn:example:output");
        assertThrows(IllegalArgumentException.class, () -> validator.validate(streamSource(XML), result));
        final StringWriter output = new StringWriter();
        result.setWriter(output);
        validator.validate(streamSource(XML), result);
        assertAugmented(new InputSource(new StringReader(output.toString())));
    }

    /**
     * Verifies that a null source triggers the {@link NullPointerException} required by JAXP even when the result is valid.
     *
     * @throws Exception Thrown if the validator cannot be created.
     */
    @Test
    void rejectsNullSource() throws Exception {
        final Validator validator = newValidator();
        assertThrows(NullPointerException.class, () -> validator.validate(null, new StreamResult(new StringWriter())));
    }

    /**
     * Checks that an ASCII writer cannot silently replace characters in names or processing instructions with question marks.
     *
     * <p>
     * A character reference is illegal in an XML name and would become literal text inside a processing instruction. Validating the same document
     * without a result first rules out a parse or schema error.
     * </p>
     *
     * @param xml a document with one unencodable character in its markup.
     * @throws Exception Thrown if validation without output or writer cleanup fails.
     */
    @ParameterizedTest
    @MethodSource("unencodableMarkup")
    void rejectsUnencodableMarkup(final String xml) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no JDK serializer for US-ASCII output");
        assertUnencodableMarkup(newValidator(MARKUP_SCHEMA), xml, StandardCharsets.US_ASCII);
    }

    /**
     * Checks the qualified name supplied by the schema even when the input contains only ASCII. The generated prefix is ASCII but the local name
     * contains a Greek letter that Latin-1 cannot represent.
     *
     * @throws Exception Thrown if validation without output or writer cleanup fails.
     */
    @Test
    void rejectsUnencodableSchemaAttributeName() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no JDK serializer for Latin-1 output");
        final Validator validator = newValidator(SCHEMA.replace("name='status'", "name='\u03c0' form='qualified'"));
        assertUnencodableMarkup(validator, "<root xmlns='urn:test'/>", StandardCharsets.ISO_8859_1);
    }

    /**
     * Checks that stream output rejects processing instruction data that would change on reparsing.
     *
     * <p>
     * The parser expands character references in the entity declaration after normalizing line breaks. This lets an actual CR or CRLF reach the
     * serializer in both XML versions. Writing either sequence literally would produce a single LF on reparsing. Writing a reference inside the
     * instruction would leave the reference as text. Validation without output must still succeed.
     * </p>
     *
     * @param version the XML version of the document.
     * @param reference the character references in the entity declaration.
     * @throws Exception Thrown if the document fails validation without serialization.
     */
    @ParameterizedTest(name = "XML {0}, reference = {1}")
    @CsvSource({"1.0, &#xD;", "1.0, &#xD;&#xA;", "1.1, &#xD;", "1.1, &#xD;&#xA;", "1.1, &#xD;&#x85;", "1.1, &#x80;", "1.1, &#x85;", "1.1, &#x2028;"})
    void rejectsUnrepresentableProcessingInstruction(final String version, final String reference) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Expat normalizes carriage returns in processing instructions and does not support XML 1.1");
        final String xml = "<?xml version='" + version + "'?><!DOCTYPE root [<!ENTITY instruction '<?test a" + reference + "b?>'>]>"
                + "<root xmlns='urn:test'>&instruction;</root>";
        final Validator validator = newValidator();
        validator.validate(streamSource(xml));
        final SAXException failure = assertThrows(SAXException.class, () -> validator.validate(streamSource(xml), new StreamResult(new StringWriter())));
        assertTrue(failure.getMessage().contains("XML " + version + " processing instruction"), failure.getMessage());
    }

    /**
     * Checks that changing and resetting the parser selection on a reused validator affects both validation entry points and the serializer for stream output.
     *
     * <p>
     * Validate before changing the feature to detect a validator that caches its first selection until reset. Observe service discovery because the
     * platform and pluggable lookups can return the same implementation. The context loader delegates every request so validation uses real providers.
     * </p>
     *
     * @param pair The input and matching output type.
     * @param initial The feature value captured by the schema.
     * @throws Exception If configuring the validator, validating or reparsing fails.
     */
    @ParameterizedTest
    @CsvSource({"STREAM, false", "STREAM, true", "SAX, false", "SAX, true"})
    @DisabledInNativeImage
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void respectsValidatorProviderSelection(final SourceResultPair pair, final boolean initial) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID);
        assumeTrue(System.getProperty(SAXParserFactory.class.getName()) == null && System.getProperty(TransformerFactory.class.getName()) == null,
                "Explicit provider properties bypass service discovery");
        final String feature = SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER;
        final SchemaFactory factory = SecureSchemaFactory.newDefaultInstance();
        try {
            factory.setFeature(feature, initial);
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            abort("The JDK schema factory does not support " + feature);
        }
        final Validator validator = factory.newSchema(streamSource(SCHEMA)).newValidator();
        assertProviderSelection(validator, pair.source.get(), pair.result.get(), initial);
        try {
            validator.setFeature(feature, !initial);
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            abort("The JDK validator does not support " + feature);
        }
        assertEquals(!initial, validator.getFeature(feature));
        assertProviderSelection(validator, pair.source.get(), null, !initial);
        final Result result = pair.result.get();
        assertProviderSelection(validator, pair.source.get(), result, !initial);
        if (result instanceof StreamResult) {
            assertAugmented(inputSource(((StreamResult) result).getWriter().toString()));
        }
        validator.reset();
        assertEquals(initial, validator.getFeature(feature));
        // After a feature change, reset() can leave the JDK validator's XMLSecurityPropertyManager null. Re-enable secure processing before reuse.
        validator.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        assertProviderSelection(validator, pair.source.get(), pair.result.get(), initial);
    }

    /**
     * Checks that each schema retains the serializer selection specified by {@code jdk.xml.overrideDefaultParser} when it was compiled.
     *
     * <p>
     * Naming a nonexistent transformer provider makes the two paths observable. The validator pinned to the JDK must still produce XML, while the
     * validator using provider discovery must report the lookup failure.
     * </p>
     *
     * @throws Exception Thrown if schema setup, validation with the JDK serializer or reparsing fails.
     */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void respectsSchemaSerializerSelection() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID);
        final SchemaFactory factory = SecureSchemaFactory.newDefaultInstance();
        final String feature = SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER;
        try {
            factory.setFeature(feature, false);
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            abort("The JDK schema factory does not support " + feature);
        }
        final Validator pinned = factory.newSchema(streamSource(SCHEMA)).newValidator();
        factory.setFeature(feature, true);
        final Validator pluggable = factory.newSchema(streamSource(SCHEMA)).newValidator();
        final String key = TransformerFactory.class.getName();
        final String saved = System.setProperty(key, "nonexistent.TransformerFactory");
        try {
            final StringWriter output = new StringWriter();
            pinned.validate(streamSource(XML), new StreamResult(output));
            assertAugmented(new InputSource(new StringReader(output.toString())));
            assertThrows(TransformerFactoryConfigurationError.class, () -> pluggable.validate(streamSource(XML), new StreamResult(new StringWriter())));
        } finally {
            if (saved == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, saved);
            }
        }
    }

    /**
     * Checks that an {@code html} root cannot switch the serializer to HTML output.
     *
     * <p>
     * HTML output can omit the closing tag for {@code br}. Reparsing the result as XML catches that omission.
     * </p>
     *
     * @throws Exception Thrown if schema compilation, validation or reparsing fails.
     */
    @Test
    void serializesHtmlElementsAsXml() throws Exception {
        final String schema = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'><xs:element name='html'/></xs:schema>";
        final Validator validator = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(schema)).newValidator();
        final StringWriter output = new StringWriter();
        validator.validate(streamSource("<html><br/></html>"), new StreamResult(output));
        final Element root = parseRoot(new InputSource(new StringReader(output.toString())));
        assertEquals("html", root.getNodeName());
        assertEquals(1, root.getElementsByTagName("br").getLength());
    }

    /**
     * Checks that UTF-8 input bytes yield the same augmented document through a writer, a byte stream and a file.
     *
     * @param directory the temporary directory for the file result.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void validatesByteStreamToAllStreamResults(@TempDir final Path directory) throws Exception {
        assertStreamOutputs(() -> new StreamSource(new ByteArrayInputStream(XML.getBytes(StandardCharsets.UTF_8))), directory);
    }

    /**
     * Checks that a local file URL accepted by the reader can supply input for both new and existing destinations.
     *
     * <p>
     * The first validation creates the output. On the second call the validator checks whether both URLs identify the same file before opening
     * the destination. Passing the complete source URL to {@link Paths#get(URI)} used to fail only on that second call.
     * </p>
     *
     * @param relative  whether to use an opaque {@code file:} URI relative to the working directory.
     * @param suffix    the optional query and fragment to append to the URL.
     * @param directory the temporary directory for the input and output files.
     * @throws Exception Thrown if file access, URI construction, validation or reparsing fails.
     */
    @ParameterizedTest(name = "relative file URL = {0}, suffix = {1}")
    @MethodSource("localFileSourceUrls")
    void validatesLocalFileSourceUrls(final boolean relative, final String suffix, @TempDir final Path directory) throws Exception {
        assumeFalse(File.separatorChar == '\\' && suffix.contains("?"), "The Windows file URL handler includes the query in the file name");
        final Validator validator = newValidator();
        final byte[] original = XML.getBytes(StandardCharsets.UTF_8);
        final Path input = Files.write(directory.resolve("input + # %20.xml"), original);
        final String systemId = fileUrl(input, relative) + suffix;
        final Path output = directory.resolve("result.xml");
        final StreamResult result = new StreamResult(output.toFile());
        validator.validate(new StreamSource(systemId), result);
        assertAugmented(new InputSource(output.toUri().toString()));

        // Remove the schema default so the first result cannot satisfy the second assertion.
        Files.write(output, original);
        validator.validate(new StreamSource(systemId), result);
        assertAugmented(new InputSource(output.toUri().toString()));
        assertArrayEquals(original, Files.readAllBytes(input));
    }

    /**
     * Checks that plain and percent-encoded absolute paths identify the same output file as {@code FILE:} and {@code file://localhost} URIs.
     *
     * @param form      the form of the output system ID.
     * @param directory the temporary directory for the output file.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @ParameterizedTest(name = "local file ID = {0}")
    @EnumSource(LocalFileId.class)
    void validatesLocalFileUris(final LocalFileId form, @TempDir final Path directory) throws Exception {
        final Path file = directory.resolve("output file.xml");
        assertFileOutput(file, form.format.apply(file));
    }

    /**
     * Checks that character input from a reader yields the same augmented document through a writer, a byte stream and a file.
     *
     * @param directory the temporary directory for the file result.
     * @throws Exception Thrown if validation or reparsing fails.
     */
    @Test
    void validatesReaderToAllStreamResults(@TempDir final Path directory) throws Exception {
        assertStreamOutputs(() -> new StreamSource(new StringReader(XML)), directory);
    }

    /**
     * Checks that a relative file name with a space and its escaped URI reference resolve to the same destination from the working directory.
     *
     * @param escaped   whether to supply the relative path as a percent-encoded URI reference.
     * @param directory the temporary directory containing the destination.
     * @throws Exception Thrown if URI construction, validation or reparsing fails.
     */
    @ParameterizedTest(name = "percent-encoded relative path = {0}")
    @ValueSource(booleans = {false, true})
    void validatesRelativeFileNameAndUri(final boolean escaped, @TempDir final Path directory) throws Exception {
        final Path file = directory.resolve("relative output.xml");
        assertFileOutput(file, relativeFileName(file, escaped));
    }

    /**
     * Checks all three output destinations when the input file is identified solely by its system ID.
     *
     * <p>
     * Repeating the file write verifies that the validator allows an existing output file when the input and output paths identify different files.
     * </p>
     *
     * @param directory the temporary directory for the input and output files.
     * @throws Exception Thrown if file access, validation or reparsing fails.
     */
    @Test
    void validatesSystemIdToAllStreamResults(@TempDir final Path directory) throws Exception {
        final Path input = Files.write(directory.resolve("validation input.xml"), XML.getBytes(StandardCharsets.UTF_8));
        assertStreamOutputs(() -> new StreamSource(input.toFile()), directory);
        final Path existing = directory.resolve("validation result.xml");
        newValidator().validate(new StreamSource(input.toFile()), new StreamResult(existing.toFile()));
        assertAugmented(new InputSource(existing.toUri().toString()));
    }
}

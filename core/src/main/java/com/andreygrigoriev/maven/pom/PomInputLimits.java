package com.andreygrigoriev.maven.pom;

import java.io.StringReader;
import java.util.List;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Checks untrusted POM documents before Maven parses their object graphs.
 *
 * @author Arvind Menon
 * @since 3.2.2
 */
public final class PomInputLimits {
  public static final int MAX_DOCUMENT_CHARS = 1_048_576;

  /**
   * Distinct parent and imported-BOM models per resolution, sideloaded ones included. Spring Boot
   * 4.1's dependency BOM alone needs about 60, so this leaves headroom for project parents and
   * extra BOMs. The four MiB character budget and the session deadline bound the actual cost.
   */
  public static final int MAX_MODELS = 256;

  /** Maximum XML element nesting depth of one POM. */
  public static final int MAX_DEPTH = 64;

  /** Maximum number of XML elements in one POM. */
  public static final int MAX_ELEMENTS = 20_000;

  /** Maximum characters of all models fetched or supplied in one resolution. */
  public static final long MAX_RESOLUTION_CHARS = 4L * MAX_DOCUMENT_CHARS;

  private PomInputLimits() {}

  /**
   * Rejects oversized bundles before parsing any member.
   *
   * @param documents sideloaded or primary POMs
   * @throws IllegalArgumentException when the bundle exceeds its budget
   */
  public static void checkBundle(List<String> documents) {
    if (documents.size() > MAX_MODELS
        || documents.stream().mapToLong(String::length).sum() > MAX_RESOLUTION_CHARS) {
      throw new IllegalArgumentException(
          "POM bundle exceeds " + MAX_MODELS + " models or 4 MiB of characters");
    }
  }

  /**
   * Rejects DTDs, excessive nesting and documents larger than one MiB of characters.
   *
   * @param xml untrusted XML content
   * @throws IllegalArgumentException when the document is invalid or exceeds a budget
   */
  public static void check(String xml) {
    if (xml == null || xml.length() > MAX_DOCUMENT_CHARS) {
      throw new IllegalArgumentException("POM exceeds one MiB of characters");
    }
    try {
      XMLStreamReader reader = newXmlInputFactory().createXMLStreamReader(new StringReader(xml));
      try {
        checkStructure(reader);
      } finally {
        reader.close();
      }
    } catch (XMLStreamException ex) {
      throw new IllegalArgumentException("Input is not valid POM XML", ex);
    }
  }

  /**
   * Creates the hardened StAX factory used for untrusted POMs: no DTDs, no external entities.
   *
   * <p>{@link XMLInputFactory#newDefaultFactory()} avoids service-loader lookup, so the same
   * provider is used on the JVM and in a native image.
   *
   * @return a new, hardened factory
   */
  public static XMLInputFactory newXmlInputFactory() {
    XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    return factory;
  }

  /**
   * Rejects a document whose nesting or element count exceeds the budget.
   *
   * @param depth the current element depth
   * @param elements elements seen so far
   * @throws IllegalArgumentException when a budget is exceeded
   */
  public static void checkElementBudget(int depth, int elements) {
    if (depth > MAX_DEPTH || elements > MAX_ELEMENTS) {
      throw new IllegalArgumentException("POM exceeds its XML depth or element budget");
    }
  }

  private static void checkStructure(XMLStreamReader reader) throws XMLStreamException {
    int depth = 0;
    int elements = 0;
    while (reader.hasNext()) {
      switch (reader.next()) {
        case XMLStreamConstants.DTD ->
            throw new IllegalArgumentException("POM DTDs are unsupported");
        case XMLStreamConstants.START_ELEMENT -> checkElementBudget(++depth, ++elements);
        case XMLStreamConstants.END_ELEMENT -> depth--;
        default -> {
          // Text, comments and processing instructions do not change structural budgets.
        }
      }
    }
  }
}

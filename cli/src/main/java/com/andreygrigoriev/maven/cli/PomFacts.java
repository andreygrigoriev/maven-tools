package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.PomInputLimits;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * The few facts the analysis commands need from a published POM, read without building a model: its
 * parent, its declared licenses and its relocation. DTDs and external entities are refused, as
 * everywhere else.
 *
 * @author Andrey Grigoriev
 * @since 0.2.0
 */
record PomFacts(
    MavenCoordinate parent,
    List<MavenRepository.License> licenses,
    MavenRepository.Relocation relocation) {

  static PomFacts read(String xml) {
    Map<String, String> parent = new HashMap<>();
    Map<String, String> relocation = new HashMap<>();
    List<MavenRepository.License> licenses = new ArrayList<>();
    Map<String, String> license = null;
    Deque<String> path = new ArrayDeque<>();
    try {
      XMLStreamReader reader =
          PomInputLimits.newXmlInputFactory().createXMLStreamReader(new StringReader(xml));
      while (reader.hasNext()) {
        int event = reader.next();
        if (event == XMLStreamConstants.START_ELEMENT) {
          path.addLast(reader.getLocalName());
          String at = String.join("/", path);
          if (at.equals("project/licenses/license")) {
            license = new HashMap<>();
          } else if (at.startsWith("project/parent/") && path.size() == 3) {
            parent.put(reader.getLocalName(), text(reader, path));
          } else if (at.startsWith("project/distributionManagement/relocation/")
              && path.size() == 4) {
            relocation.put(reader.getLocalName(), text(reader, path));
          } else if (license != null && path.size() == 4 && at.startsWith("project/licenses/")) {
            license.put(reader.getLocalName(), text(reader, path));
          }
        } else if (event == XMLStreamConstants.END_ELEMENT) {
          if (license != null && String.join("/", path).equals("project/licenses/license")) {
            String name = license.get("name");
            if (name != null && !name.isBlank()) {
              licenses.add(new MavenRepository.License(name.trim(), license.get("url")));
            }
            license = null;
          }
          path.pollLast();
        }
      }
    } catch (XMLStreamException ex) {
      throw new IllegalStateException("Invalid POM: " + ex.getMessage(), ex);
    }
    MavenCoordinate parentCoordinate =
        filled(parent.get("groupId"))
                && filled(parent.get("artifactId"))
                && filled(parent.get("version"))
            ? MavenCoordinate.of(
                parent.get("groupId"), parent.get("artifactId"), parent.get("version"))
            : null;
    MavenRepository.Relocation moved =
        relocation.isEmpty()
            ? null
            : new MavenRepository.Relocation(
                relocation.get("groupId"),
                relocation.get("artifactId"),
                relocation.get("version"),
                relocation.get("message"));
    return new PomFacts(parentCoordinate, List.copyOf(licenses), moved);
  }

  /** Reads an element's text and pops it from the path, since the reader is now past its end. */
  private static String text(XMLStreamReader reader, Deque<String> path) throws XMLStreamException {
    String value = reader.getElementText().trim();
    path.removeLast();
    return value;
  }

  private static boolean filled(String value) {
    return value != null && !value.isBlank() && !value.contains("${");
  }
}

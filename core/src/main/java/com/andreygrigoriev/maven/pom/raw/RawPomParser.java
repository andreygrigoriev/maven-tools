package com.andreygrigoriev.maven.pom.raw;

import com.andreygrigoriev.maven.pom.PomInputLimits;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Parses untrusted POM XML into a {@link RawModel} with the JDK's StAX parser.
 *
 * <p>Size, depth and element budgets from {@link PomInputLimits} are enforced while streaming,
 * before any model object is built; DTDs and external entities are rejected. Only the elements the
 * resolver uses are read. Unknown elements are skipped, so comments, CDATA, reordered fields and
 * namespaced or non-namespaced {@code <project>} roots all parse. Element text is trimmed, as
 * Maven's own reader does.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public final class RawPomParser {

  private RawPomParser() {}

  /**
   * Parses one POM document.
   *
   * @param xml untrusted POM XML
   * @return the raw model
   * @throws IllegalArgumentException when the document is not a POM, is malformed, contains a DTD
   *     or exceeds a budget
   */
  public static RawModel parse(String xml) {
    Node project = readTree(xml);
    if (!"project".equals(project.name())) {
      throw new IllegalArgumentException(
          "Input is not a valid POM: root element is <" + project.name() + ">, not <project>");
    }
    return toModel(project);
  }

  // ---------------------------------------------------------------------------------------------
  // Streaming into a small element tree. The tree is bounded by the element budget, so the
  // object graph never exceeds what the limits allow.

  private record Node(String name, String text, List<Node> children) {

    Node child(String childName) {
      for (Node child : children) {
        if (child.name.equals(childName)) return child;
      }
      return null;
    }

    String text(String childName) {
      Node child = child(childName);
      return child == null ? null : child.text;
    }

    List<Node> children(String wrapper, String element) {
      Node container = child(wrapper);
      if (container == null) return List.of();
      return container.children.stream().filter(node -> node.name.equals(element)).toList();
    }
  }

  private static final class Builder {
    private final String name;
    private final StringBuilder text = new StringBuilder();
    private final List<Node> children = new ArrayList<>();

    Builder(String name) {
      this.name = name;
    }

    Node build() {
      return new Node(name, text.toString().trim(), List.copyOf(children));
    }
  }

  private static Node readTree(String xml) {
    if (xml == null || xml.length() > PomInputLimits.MAX_DOCUMENT_CHARS) {
      throw new IllegalArgumentException("POM exceeds one MiB of characters");
    }
    try {
      XMLStreamReader reader =
          PomInputLimits.newXmlInputFactory().createXMLStreamReader(new StringReader(xml));
      try {
        return stream(reader);
      } finally {
        reader.close();
      }
    } catch (XMLStreamException ex) {
      throw new IllegalArgumentException("Input is not a valid POM: " + ex.getMessage(), ex);
    }
  }

  private static Node stream(XMLStreamReader reader) throws XMLStreamException {
    Deque<Builder> open = new ArrayDeque<>();
    Node root = null;
    int elements = 0;
    while (reader.hasNext()) {
      switch (reader.next()) {
        case XMLStreamConstants.DTD ->
            throw new IllegalArgumentException("POM DTDs are unsupported");
        case XMLStreamConstants.START_ELEMENT -> {
          PomInputLimits.checkElementBudget(open.size() + 1, ++elements);
          open.push(new Builder(reader.getLocalName()));
        }
        case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
          if (!open.isEmpty()) open.peek().text.append(reader.getText());
        }
        case XMLStreamConstants.END_ELEMENT -> {
          Node node = open.pop().build();
          if (open.isEmpty()) {
            root = node;
          } else {
            open.peek().children.add(node);
          }
        }
        default -> {
          // Comments, processing instructions and whitespace carry no model data.
        }
      }
    }
    if (root == null) {
      throw new IllegalArgumentException("Input is not a valid POM: no root element");
    }
    return root;
  }

  // ---------------------------------------------------------------------------------------------
  // Mapping the element tree to records.

  private static RawModel toModel(Node project) {
    Node parentNode = project.child("parent");
    RawParent parent =
        parentNode == null
            ? null
            : new RawParent(
                parentNode.text("groupId"),
                parentNode.text("artifactId"),
                parentNode.text("version"));
    Node build = project.child("build");
    return new RawModel(
        project.text("modelVersion"),
        project.text("groupId"),
        project.text("artifactId"),
        project.text("version"),
        project.text("packaging"),
        project.text("name"),
        project.text("description"),
        project.text("url"),
        parent,
        properties(project),
        dependencies(project.children("dependencies", "dependency")),
        managedDependencies(project),
        build == null ? List.of() : plugins(build.children("plugins", "plugin")),
        build == null || build.child("pluginManagement") == null
            ? List.of()
            : plugins(build.child("pluginManagement").children("plugins", "plugin")),
        profiles(project.children("profiles", "profile")));
  }

  private static Map<String, String> properties(Node owner) {
    Node properties = owner.child("properties");
    Map<String, String> result = new LinkedHashMap<>();
    if (properties != null) {
      for (Node property : properties.children) {
        result.put(property.name, property.text);
      }
    }
    return result;
  }

  private static List<RawDependency> managedDependencies(Node owner) {
    Node management = owner.child("dependencyManagement");
    return management == null
        ? List.of()
        : dependencies(management.children("dependencies", "dependency"));
  }

  private static List<RawDependency> dependencies(List<Node> nodes) {
    return nodes.stream()
        .map(
            node ->
                new RawDependency(
                    node.text("groupId"),
                    node.text("artifactId"),
                    node.text("version"),
                    node.text("type"),
                    node.text("classifier"),
                    node.text("scope")))
        .toList();
  }

  private static List<RawPlugin> plugins(List<Node> nodes) {
    return nodes.stream()
        .map(
            node ->
                new RawPlugin(
                    node.text("groupId"),
                    node.text("artifactId"),
                    node.text("version"),
                    dependencies(node.children("dependencies", "dependency"))))
        .toList();
  }

  private static List<RawProfile> profiles(List<Node> nodes) {
    List<RawProfile> profiles = new ArrayList<>(nodes.size());
    for (Node node : nodes) {
      Node activation = node.child("activation");
      boolean activeByDefault =
          activation != null && "true".equals(activation.text("activeByDefault"));
      boolean environment =
          activation != null
              && (activation.child("jdk") != null
                  || activation.child("os") != null
                  || activation.child("property") != null
                  || activation.child("file") != null);
      String id = node.text("id");
      profiles.add(
          new RawProfile(
              id == null ? "default" : id,
              activeByDefault,
              environment,
              properties(node),
              dependencies(node.children("dependencies", "dependency")),
              managedDependencies(node)));
    }
    return profiles;
  }
}

package com.andreygrigoriev.maven.cli;

import com.andreygrigoriev.maven.model.MavenCoordinate;
import com.andreygrigoriev.maven.pom.EffectiveDependency;
import com.andreygrigoriev.maven.pom.EffectivePomResult;
import com.andreygrigoriev.maven.pom.ManagedAlternative;
import com.andreygrigoriev.maven.pom.ManagedDeclaration;
import com.andreygrigoriev.maven.pom.PluginDeclaration;
import com.andreygrigoriev.maven.pom.PluginDependencyDeclaration;
import com.andreygrigoriev.maven.pom.PropertyOverride;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Writes resolution results as JSON. Hand-written rather than reflective so the native image needs
 * no reflection configuration; field names match the record components.
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class Json {

  private final StringBuilder out = new StringBuilder();
  private boolean first = true;

  private Json() {}

  static String result(String path, EffectivePomResult result) {
    Json json = new Json();
    json.write(path, result);
    return json.out.toString();
  }

  static String error(String path, String message) {
    Json json = new Json();
    json.begin();
    json.field("pom", path);
    json.field("error", message);
    json.end();
    return json.out.toString();
  }

  private void write(String path, EffectivePomResult result) {
    begin();
    field("pom", path);
    array("dependencies", result.dependencies(), Json::dependency);
    array("parentChain", result.parentChain(), Json::coordinate);
    array("rootImportedBoms", result.rootImportedBoms(), Json::coordinate);
    array("rootManagedDeclarations", result.rootManagedDeclarations(), Json::managed);
    array(
        "rootPluginDependencyDeclarations",
        result.rootPluginDependencyDeclarations(),
        Json::pluginDependency);
    array("rootPluginDeclarations", result.rootPluginDeclarations(), Json::plugin);
    array("propertyOverrides", result.propertyOverrides(), Json::override);
    array("warnings", result.warnings(), (json, warning) -> json.value(warning));
    end();
  }

  private static void dependency(Json json, EffectiveDependency dependency) {
    json.begin();
    json.field("groupId", dependency.groupId());
    json.field("artifactId", dependency.artifactId());
    json.field("effectiveVersion", dependency.effectiveVersion());
    json.field("source", dependency.source().name());
    if (dependency.managedBy().isPresent()) {
      json.key("managedBy");
      coordinate(json, dependency.managedBy().get());
    }
    json.array("conflicts", dependency.conflicts(), Json::alternative);
    json.literal("directlyEditable", String.valueOf(dependency.directlyEditable()));
    json.end();
  }

  private static void alternative(Json json, ManagedAlternative alternative) {
    json.begin();
    json.field("version", alternative.version());
    json.key("managedBy");
    coordinate(json, alternative.managedBy());
    json.end();
  }

  private static void coordinate(Json json, MavenCoordinate coordinate) {
    json.begin();
    json.field("groupId", coordinate.groupId());
    json.field("artifactId", coordinate.artifactId());
    json.field("version", coordinate.version());
    json.end();
  }

  private static void managed(Json json, ManagedDeclaration declaration) {
    json.begin();
    json.field("groupId", declaration.groupId());
    json.field("artifactId", declaration.artifactId());
    json.field("version", declaration.version());
    json.field("editTarget", declaration.editTarget());
    json.field("propertyName", declaration.propertyName());
    json.end();
  }

  private static void plugin(Json json, PluginDeclaration declaration) {
    json.begin();
    json.field("groupId", declaration.groupId());
    json.field("artifactId", declaration.artifactId());
    json.field("version", declaration.version());
    json.field("editTarget", declaration.editTarget());
    json.field("propertyName", declaration.propertyName());
    json.field("declaredIn", declaration.declaredIn());
    json.end();
  }

  private static void pluginDependency(Json json, PluginDependencyDeclaration declaration) {
    json.begin();
    json.field("groupId", declaration.groupId());
    json.field("artifactId", declaration.artifactId());
    json.field("version", declaration.version());
    json.field("editTarget", declaration.editTarget());
    json.field("propertyName", declaration.propertyName());
    json.field("pluginGroupId", declaration.pluginGroupId());
    json.field("pluginArtifactId", declaration.pluginArtifactId());
    json.field("declaredIn", declaration.declaredIn());
    json.end();
  }

  private static void override(Json json, PropertyOverride override) {
    json.begin();
    json.field("propertyName", override.propertyName());
    json.field("pinnedValue", override.pinnedValue());
    json.field("inheritedValue", override.inheritedValue());
    json.field("definedIn", override.definedIn());
    json.array("affects", override.affects(), (inner, value) -> inner.value(value));
    json.literal("affectedCount", String.valueOf(override.affectedCount()));
    json.end();
  }

  private void begin() {
    separate();
    out.append('{');
    first = true;
  }

  private void end() {
    out.append('}');
    first = false;
  }

  private <T> void array(String name, List<T> values, BiConsumer<Json, T> writer) {
    key(name);
    out.append('[');
    first = true;
    for (T value : values) writer.accept(this, value);
    out.append(']');
    first = false;
  }

  /** Writes a string field; null values are omitted. */
  private void field(String name, String value) {
    if (value == null) return;
    key(name);
    string(value);
    first = false;
  }

  private void literal(String name, String value) {
    key(name);
    out.append(value);
    first = false;
  }

  private void key(String name) {
    separate();
    string(name);
    out.append(':');
    first = true;
  }

  private void value(String value) {
    separate();
    string(value);
    first = false;
  }

  private void separate() {
    if (!first) out.append(',');
  }

  private void string(String value) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}

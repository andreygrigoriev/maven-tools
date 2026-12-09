package com.andreygrigoriev.maven.pom.custom;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The checks Maven's model validator applies to an effective model at its minimal validation level.
 * A violation is a model error: for an imported BOM it means Maven's build of that BOM fails and
 * the import contributes nothing, so the custom engine must apply the same checks to stay in
 * parity. Violations in the root model do not change the root's result; they are reported as
 * warnings, as with the Maven engine.
 *
 * <p>Not checked: {@code system}-scope paths (the resolver does not read {@code <systemPath>}).
 *
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
final class EffectiveModelValidator {

  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_\\-.]+");

  private EffectiveModelValidator() {}

  /**
   * Validates an effective model after management injection.
   *
   * @param imported true for an imported BOM, whose violations are model errors; false for the
   *     root, whose violations are warnings
   */
  static void validate(
      WorkingModel model,
      List<WorkingDependency> management,
      ResolutionSession session,
      boolean imported) {
    Problems problems = imported ? session::error : session::warn;
    String self = String.valueOf(model.raw.coordinate().toCoordinateString());
    notEmpty(problems, self, "modelVersion", model.raw.modelVersion());
    validId(problems, self, "groupId", model.groupId);
    validId(problems, self, "artifactId", model.artifactId);
    notEmpty(problems, self, "packaging", model.field("packaging"));
    notEmpty(problems, self, "version", model.version);
    for (WorkingDependency dependency : model.dependencies) {
      String prefix = "dependencies.dependency.";
      validId(problems, self, prefix + "groupId", dependency.groupId());
      validId(problems, self, prefix + "artifactId", dependency.artifactId());
      if (dependency.version() == null || dependency.version().isEmpty()) {
        problems.add(
            "'"
                + prefix
                + "version' for "
                + dependency.key().display()
                + ":"
                + dependency.key().type()
                + " is missing in "
                + self);
      }
    }
    for (WorkingDependency entry : management) {
      String prefix = "dependencyManagement.dependencies.dependency.";
      validId(problems, self, prefix + "groupId", entry.groupId());
      validId(problems, self, prefix + "artifactId", entry.artifactId());
    }
  }

  @FunctionalInterface
  private interface Problems {
    void add(String problem);
  }

  private static void notEmpty(Problems problems, String model, String field, String value) {
    if (value == null || value.isEmpty()) {
      problems.add("'" + field + "' is missing in " + model);
    }
  }

  private static void validId(Problems problems, String model, String field, String value) {
    if (value == null || value.isEmpty()) {
      problems.add("'" + field + "' is missing in " + model);
    } else if (!ID.matcher(value).matches()) {
      problems.add(
          "'"
              + field
              + "' with value '"
              + value
              + "' does not match a valid id pattern in "
              + model);
    }
  }
}

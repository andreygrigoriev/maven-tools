package com.andreygrigoriev.maven.pom.raw;

/**
 * A {@code <parent>} element. {@code <relativePath>} is deliberately not read: parents are only
 * resolved by coordinates, never from the local filesystem.
 *
 * @param groupId declared groupId
 * @param artifactId declared artifactId
 * @param version declared version
 * @author Andrey Grigoriev
 * @since 3.4.0
 */
public record RawParent(String groupId, String artifactId, String version) {}

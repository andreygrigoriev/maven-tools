/**
 * Effective POM resolution: the effective version of every dependency a POM declares.
 *
 * <p>Resolves the effective version of each declared dependency in a POM by walking the parent
 * chain, applying {@code <dependencyManagement>}, and resolving BOM imports ({@code
 * <scope>import</scope><type>pom</type>}). Parent and BOM fetches go through a {@link
 * com.andreygrigoriev.maven.pom.PomFetcher} the caller supplies (the CLI's fetches from a Maven
 * repository over HTTP); callers can add a bundle of POM strings (sibling modules, unreleased
 * parents) that take precedence via {@link com.andreygrigoriev.maven.pom.InMemoryPomFetcher} +
 * {@link com.andreygrigoriev.maven.pom.CompositePomFetcher}.
 *
 * <p>Scoped to declared-dep resolution only: no transitive dependency walking and no scope
 * downgrade rules. The output is the set of {@code <dependencies>} in the input POM with effective
 * versions, classification ({@link com.andreygrigoriev.maven.pom.Source#EXPLICIT}, {@link
 * com.andreygrigoriev.maven.pom.Source#MANAGED}, {@link
 * com.andreygrigoriev.maven.pom.Source#EXPLICIT_OVERRIDE}), the managing BOM or parent coordinate
 * where applicable, and any losing {@link com.andreygrigoriev.maven.pom.ManagedAlternative
 * candidate versions} from competing BOMs. Direct non-import root {@code <dependencyManagement>}
 * entries with an unambiguous literal or root-owned property edit are also surfaced as {@link
 * com.andreygrigoriev.maven.pom.ManagedDeclaration} values for upgrade automation. Dependencies
 * declared directly under root build plugins and plugin management are surfaced as {@link
 * com.andreygrigoriev.maven.pom.PluginDependencyDeclaration} values with their owner plugin.
 *
 * <p>The effective model comes from a {@link com.andreygrigoriev.maven.pom.ModelEngine}: the custom
 * engine in {@code com.andreygrigoriev.maven.pom.custom}, held to Apache Maven Model Builder's
 * results by the differential tests of the pom-maven module. The original custom resolver followed
 * the MIT-licensed <a href="https://github.com/maxxq-org/maxxq-maven">maxxq-org/maxxq-maven</a> by
 * Guy Chauliac.
 *
 * @author Arvind Menon
 * @since 3.0.0
 */
package com.andreygrigoriev.maven.pom;

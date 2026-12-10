# maven-tools: common development tasks. Run `make help` for the list.

MVNW        := ./mvnw -B
NATIVE_BIN  := cli/target/maven-tools
CLI_JAR      = $(firstword $(wildcard cli/target/maven-tools-cli-*.jar))

# GraalVM used by `make native`. Defaults to JAVA_HOME; override with
#   make native GRAALVM_HOME=/path/to/graalvm
GRAALVM_HOME ?= $(JAVA_HOME)

# Where `make install` puts the native binary and `make skill` links the skill.
PREFIX      ?= $(HOME)/.local
SKILLS_DIR  ?= $(HOME)/.claude/skills

# Differential fuzzing (`make fuzz`, `make parity`).
FUZZ_CASES  ?= 20000
FUZZ_SEED   ?= $(shell date +%s)

.DEFAULT_GOAL := help
.PHONY: help build jar test verify format format-check corpus fuzz parity native smoke \
        install uninstall skill unskill clean

help: ## Show this help
	@awk 'BEGIN {FS = ":.*## "} /^[a-zA-Z_-]+:.*## / {printf "  \033[36m%-13s\033[0m %s\n", $$1, $$2}' $(MAKEFILE_LIST)

build: ## Compile all modules and run unit tests
	$(MVNW) install

jar: ## Build the CLI jar without tests (cli/target/maven-tools-cli-<version>.jar)
	$(MVNW) -pl cli -am package -DskipTests

test: ## Run unit tests
	$(MVNW) test

verify: ## What CI runs first: clean build, unit tests and format check
	$(MVNW) clean verify -Pci

format: ## Format Java sources (google-java-format)
	$(MVNW) -q com.spotify.fmt:fmt-maven-plugin:format

format-check: ## Check formatting without changing files
	$(MVNW) -q com.spotify.fmt:fmt-maven-plugin:check

corpus: ## Compare both engines on the real-POM corpus (needs network)
	$(MVNW) -pl pom-maven -am verify -Pintegration \
	  -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false \
	  -Dit.test=PomCorpusIT -Dfailsafe.failIfNoSpecifiedTests=false

fuzz: ## Run the differential fuzzer (FUZZ_CASES, FUZZ_SEED)
	$(MVNW) -pl pom-maven -am test \
	  -Dtest='Differential*Test' -Dsurefire.failIfNoSpecifiedTests=false \
	  -DargLine="-Ddifferential.fuzz.cases=$(FUZZ_CASES) -Ddifferential.fuzz.seed=$(FUZZ_SEED)"

parity: ## The CI parity job: fixtures, extended fuzz and the corpus
	$(MVNW) -pl pom-maven -am verify -Pintegration \
	  -Dtest='Differential*Test' -Dsurefire.failIfNoSpecifiedTests=false \
	  -Dit.test=PomCorpusIT -Dfailsafe.failIfNoSpecifiedTests=false \
	  -DargLine="-Ddifferential.fuzz.cases=$(FUZZ_CASES) -Ddifferential.fuzz.seed=$(FUZZ_SEED)"

native: ## Build the native executable with GraalVM (cli/target/maven-tools)
	@test -x "$(GRAALVM_HOME)/bin/native-image" || \
	  { echo "native-image not found in GRAALVM_HOME=$(GRAALVM_HOME); set GRAALVM_HOME to a GraalVM 25 install" >&2; exit 1; }
	JAVA_HOME="$(GRAALVM_HOME)" PATH="$(GRAALVM_HOME)/bin:$$PATH" \
	  $(MVNW) -pl cli -am -Pnative-cli package -DskipTests

smoke: ## Resolve this repo's own POMs with the native binary, else the jar
	@if [ -x $(NATIVE_BIN) ]; then run="$(NATIVE_BIN)"; \
	 elif [ -n "$(CLI_JAR)" ]; then run="java -jar $(CLI_JAR)"; \
	 else echo "nothing to run: make jar or make native first" >&2; exit 1; fi; \
	 $$run resolve --sideload pom.xml cli/pom.xml && \
	 $$run resolve-all --json pom.xml core/pom.xml pom-maven/pom.xml cli/pom.xml \
	   | python3 skills/maven-pom-resolve/scripts/summarize.py

install: native ## Build and install the native binary to $(PREFIX)/bin
	install -d "$(PREFIX)/bin"
	install -m 0755 $(NATIVE_BIN) "$(PREFIX)/bin/maven-tools"
	@echo "installed $(PREFIX)/bin/maven-tools"

uninstall: ## Remove the installed binary
	rm -f "$(PREFIX)/bin/maven-tools"

skill: ## Link the agent skill into $(SKILLS_DIR)
	install -d "$(SKILLS_DIR)"
	ln -sfn "$(CURDIR)/skills/maven-pom-resolve" "$(SKILLS_DIR)/maven-pom-resolve"
	@echo "linked $(SKILLS_DIR)/maven-pom-resolve -> $(CURDIR)/skills/maven-pom-resolve"

unskill: ## Remove the skill link
	@if [ -L "$(SKILLS_DIR)/maven-pom-resolve" ]; then rm "$(SKILLS_DIR)/maven-pom-resolve"; fi

clean: ## Remove build output
	$(MVNW) -q clean

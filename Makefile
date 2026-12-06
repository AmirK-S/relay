# Requires a JDK 21 (JAVA_HOME or java on PATH) and Python 3. `make reproduce` needs no network
# beyond the one-time Maven dependency download and no API key.
MVNW   := relay-runtime/mvnw -f relay-runtime/pom.xml
JAR    := relay-runtime/target/relay.jar
RELAY  := java -jar $(JAR)
PY     := python3
VENV   := .venv

.PHONY: build test java-test py-test run run-pilot reproduce clean reproduce-v2

build: $(JAR)

$(JAR): $(shell find relay-runtime/src relay-runtime/pom.xml -type f)
	$(MVNW) -q package -DskipTests

java-test:
	$(MVNW) -q test

$(VENV)/bin/pytest:
	$(PY) -m venv $(VENV)
	$(VENV)/bin/pip install -q -r requirements-v2.txt

py-test: $(VENV)/bin/pytest
	$(VENV)/bin/python -m pytest -q experiment

test: java-test py-test

# Real model calls. Needs ADAPTION_API_KEY in the environment (export ADAPTION_API_KEY=...).
# The confirmatory run itself was started with --parallel 12 and, after one restart, --parallel 32
# (README, "Exact run commands"); `make run` below uses 8. Parallelism does not enter the results.
run-pilot: build
	$(PY) experiment/plan.py --split pilot --reps 3 --out plans/pilot.jsonl
	$(RELAY) run --plan plans/pilot.jsonl --out traces/pilot --parallel 8

run: build
	$(PY) experiment/plan.py --split confirmatory --reps 5 --out plans/confirmatory.jsonl
	$(RELAY) run --plan plans/confirmatory.jsonl --out traces/confirmatory --parallel 8 --max-calls 1500
	$(MAKE) reproduce

# Offline: replay every recorded trace, check hashes against the committed ones, regenerate tables.
reproduce: build
	$(RELAY) replay-all --dir traces/confirmatory --out results/replayed-hashes.tsv
	diff -q results/final-hashes.tsv results/replayed-hashes.tsv
	$(PY) experiment/analyze.py --traces traces/confirmatory --out results/tables.new.md --title "Confirmatory results"
	diff -q results/tables.md results/tables.new.md
	$(PY) experiment/posthoc.py --traces traces/confirmatory --review results/review --out results/posthoc.new.md
	diff -q results/posthoc.md results/posthoc.new.md
	@rm -f results/replayed-hashes.tsv results/tables.new.md results/posthoc.new.md
	@echo "reproduced: hashes and tables identical"

clean:
	rm -rf relay-runtime/target $(VENV)

# ---------------------------------------------------------------- v2
# Offline: replays every v2 trace (confirmatory blocks and extraction suite) from its recorded responses,
# compares final hashes with the committed ones, re-certifies the frozen scenarios, re-evaluates every branch,
# regenerates the tables, the summary, the figure and the post hoc file, and diffs all of them against the
# committed files.
RELAY2 := java -cp $(JAR) dev.relay.v2.cli.RelayV2
V2     := results/v2
SCEN   := experiment/v2/scenarios/test
VPY    := $(VENV)/bin/python

reproduce-v2: build $(VENV)/bin/pytest
	$(RELAY2) check-scenarios --dir $(SCEN)/public --hidden $(SCEN)/hidden
	$(RELAY2) replay-all --dir traces/v2/confirmatory --out $(V2)/replayed-hashes.tsv
	diff -q $(V2)/final-hashes.tsv $(V2)/replayed-hashes.tsv
	$(RELAY2) replay-all --dir traces/v2/suite-test --out $(V2)/replayed-suite-hashes.tsv
	diff -q $(V2)/suite-hashes.tsv $(V2)/replayed-suite-hashes.tsv
	$(RELAY2) evaluate --traces traces/v2/confirmatory --hidden $(SCEN)/hidden --out $(V2)/outcomes.new.jsonl
	diff -q $(V2)/outcomes.jsonl $(V2)/outcomes.new.jsonl
	$(VPY) experiment/v2/analyze_v2.py --outcomes $(V2)/outcomes.new.jsonl --suite traces/v2/suite-test --plan plans/v2/confirmatory.jsonl \
		--out $(V2)/results.new.md --summary $(V2)/summary.new.json --figure $(V2)/figure.new.svg --title "Relay v2: confirmatory results"
	diff -q $(V2)/results.md $(V2)/results.new.md
	diff -q $(V2)/summary.json $(V2)/summary.new.json
	diff -q $(V2)/figure.svg $(V2)/figure.new.svg
	$(VPY) experiment/v2/posthoc_v2.py --outcomes $(V2)/outcomes.new.jsonl --suite traces/v2/suite-test --out $(V2)/posthoc.new.md
	diff -q $(V2)/posthoc.md $(V2)/posthoc.new.md
	@rm -f $(V2)/posthoc.new.md
	$(RELAY2) gate-sensitivity --traces traces/v2/confirmatory --out $(V2)/gate-sens.new.jsonl
	$(RELAY2) gate-sensitivity --traces traces/v2/suite-test --out $(V2)/gate-sens-suite.new.jsonl
	$(RELAY2) evaluate --traces traces/v2/confirmatory --hidden $(SCEN)/hidden --hardened yes --out $(V2)/outcomes-hardened.new.jsonl
	$(VPY) experiment/v2/hardening_sensitivity.py --gate $(V2)/gate-sens.new.jsonl --gate-suite $(V2)/gate-sens-suite.new.jsonl \
		--outcomes $(V2)/outcomes.jsonl --hardened-outcomes $(V2)/outcomes-hardened.new.jsonl --out $(V2)/hardening-sensitivity.new.md
	diff -q $(V2)/hardening-sensitivity.md $(V2)/hardening-sensitivity.new.md
	$(VPY) experiment/v2/posthoc_review.py --out $(V2)/review/posthoc-review.new.md
	diff -q $(V2)/review/posthoc-review.md $(V2)/review/posthoc-review.new.md
	@rm -f $(V2)/review/posthoc-review.new.md
	@rm -f $(V2)/gate-sens.new.jsonl $(V2)/gate-sens-suite.new.jsonl $(V2)/outcomes-hardened.new.jsonl $(V2)/hardening-sensitivity.new.md
	@rm -f $(V2)/replayed-hashes.tsv $(V2)/replayed-suite-hashes.tsv $(V2)/outcomes.new.jsonl $(V2)/results.new.md $(V2)/summary.new.json $(V2)/figure.new.svg
	@echo "reproduced v2: hashes, outcomes, tables, summary and figure identical"

# Requires a JDK 21 (JAVA_HOME or java on PATH) and Python 3. `make reproduce` needs no network
# beyond the one-time Maven dependency download and no API key.
MVNW   := relay-runtime/mvnw -f relay-runtime/pom.xml
JAR    := relay-runtime/target/relay.jar
RELAY  := java -jar $(JAR)
PY     := python3
VENV   := .venv

.PHONY: build test java-test py-test run run-pilot reproduce clean

build: $(JAR)

$(JAR): $(shell find relay-runtime/src relay-runtime/pom.xml -type f)
	$(MVNW) -q package -DskipTests

java-test:
	$(MVNW) -q test

$(VENV)/bin/pytest:
	$(PY) -m venv $(VENV)
	$(VENV)/bin/pip install -q pytest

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

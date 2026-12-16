.PHONY: fmt fmt-check clippy test-unit test-local test-integration test-debugger-socket clean coverage coverage-xml coverage-json coverage-report-json coverage-domain-list coverage-domain-evidence coverage-domain-audit coverage-domain-gate test ci ci-domains ci-domain-tests ci-domain-coverage cobertura

fmt:
	cargo fmt --all

fmt-check:
	cargo fmt --all -- --check

clippy:
	cargo clippy --workspace --all-targets --all-features -- -D warnings

test-unit:
	cargo test --workspace --lib --bins --all-features --no-fail-fast

# Compatibility entry point: repository-local verification is unit-only.
test-local: test-unit

# Explicit opt-in, orchestrated by ../tooling; test sources stay in this repository.
test-integration:
	cargo test --workspace --tests --all-features --no-fail-fast

test-debugger-socket:
	cargo test -p prometeu-host-desktop-winit --lib runner::tests -- --ignored

clean:
	cargo llvm-cov clean --workspace

coverage:
	cargo llvm-cov --workspace --lib --bins --all-features --html --output-dir target/llvm-cov

coverage-report-json:
	cargo llvm-cov report --json --output-path target/llvm-cov/report.json

coverage-xml:
	cargo llvm-cov report --cobertura --output-path target/llvm-cov/cobertura.xml

coverage-json:
	cargo llvm-cov report --json --summary-only --output-path target/llvm-cov/summary.json

coverage-domain-list:
	./scripts/coverage-domain-evidence.sh --list

coverage-domain-audit:
	python3 scripts/audit-coverage-domains.py --report target/llvm-cov/report.json

coverage-domain-evidence:
	@if [ -z "$(DOMAIN)" ]; then \
		echo "usage: make coverage-domain-evidence DOMAIN=<domain>"; \
		exit 1; \
	fi
	./scripts/coverage-domain-evidence.sh "$(DOMAIN)"

coverage-domain-gate:
	./scripts/coverage-domain-evidence.sh --check-all

test: fmt-check clippy test-unit
# Local and GitHub entry point; Jenkins exposes the same targets as stages.
CI_DOMAIN_TEST_STEPS = fmt-check clippy test-unit
CI_DOMAIN_COVERAGE_STEPS = clean coverage coverage-report-json coverage-xml coverage-json coverage-domain-audit coverage-domain-gate

ci: ci-domains
ci-domains:
	+@$(MAKE) --no-print-directory -j1 ci-domain-tests
	+@$(MAKE) --no-print-directory -j1 ci-domain-coverage

ci-domain-tests:
	+@set -e; for step in $(CI_DOMAIN_TEST_STEPS); do $(MAKE) --no-print-directory -j1 $$step; done

ci-domain-coverage:
	rm -rf target/llvm-cov
	+@set -e; for step in $(CI_DOMAIN_COVERAGE_STEPS); do $(MAKE) --no-print-directory -j1 $$step; done

cobertura: coverage-xml coverage-json

prometeu-os:
	cargo run --release -p prometeu-host-desktop-winit -- --games-root test-cartridges


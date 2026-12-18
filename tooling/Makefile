PYTHON ?= python3
VENV_PYTHON := .venv/bin/python
RUFF := .venv/bin/ruff

$(VENV_PYTHON):
	"$(PYTHON)" -m venv .venv

$(RUFF): $(VENV_PYTHON)
	"$(VENV_PYTHON)" -m pip install ruff

.PHONY: help venv dev studio os build build-runtime build-studio qualify-runtime verify clean nuke unit-tests-runtime unit-tests-studio unit-tests integration-tests integration-tests-project desktop-tests tests coverage format-python format-python-check format format-check
.DEFAULT_GOAL := help
.NOTPARALLEL:

format-python: $(RUFF)
	"$(RUFF)" format ..

format-python-check: $(RUFF)
	"$(RUFF)" format --check ..

format: format-python
	@cd ../runtime && cargo fmt --all
	@cd ../studio && ./gradlew spotlessApply
	@cd ../integration-tests && ./gradlew spotlessApply

format-check: format-python-check
	@cd ../runtime && cargo fmt --all -- --check
	@cd ../studio && ./gradlew spotlessCheck
	@cd ../integration-tests && ./gradlew spotlessCheck

venv: $(VENV_PYTHON)

# A report directory belongs to one workflow invocation.
WORKFLOWS := build build-runtime build-studio qualify-runtime unit-tests-runtime unit-tests-studio unit-tests integration-tests integration-tests-project desktop-tests tests coverage verify
ifneq ($(word 2,$(filter $(WORKFLOWS),$(MAKECMDGOALS))),)
$(error Invoke one tooling workflow per make command)
endif

# Every Make invocation owns an explicit report directory shared by its actions.
PROMETEU_RUN_DIR := $(shell PYTHONPATH=scripts "$(PYTHON)" -B -c 'from configuration import Configuration; import uuid; print(Configuration().reports / uuid.uuid4().hex)')
export PROMETEU_RUN_DIR

help:
	@printf '%s\n' 'Targets: dev studio os build build-runtime build-studio qualify-runtime verify unit-tests-runtime unit-tests-studio unit-tests integration-tests integration-tests-project desktop-tests tests coverage clean nuke format format-check'

dev:
	@"$(PYTHON)" scripts/dev.py dev

studio os:
	@"$(PYTHON)" scripts/dev.py $@

# Make executes each prerequisite list in order because parallel execution is disabled.
ACTIONS := doctor tooling-checks prepare-development build-runtime build-studio qualify promote-runtime pbx-inspector local-runtime-tests local-studio-tests runtime-unit-gate studio-unit-gate integration-gate integration-project desktop-tests runtime-coverage studio-coverage finish
.PHONY: $(addprefix action-,$(ACTIONS))
$(addprefix action-,$(ACTIONS)): venv
	@"$(VENV_PYTHON)" scripts/actions/$(@:action-%=%).py

build: action-doctor action-build-runtime action-build-studio action-finish
build-runtime: action-doctor action-build-runtime action-finish
build-studio: action-doctor action-build-studio action-finish
qualify-runtime: action-doctor action-build-runtime action-qualify action-promote-runtime action-finish
unit-tests-runtime: action-doctor action-local-runtime-tests action-finish
unit-tests-studio: action-doctor action-local-studio-tests action-finish
unit-tests: action-doctor action-local-runtime-tests action-local-studio-tests action-finish
integration-tests: action-doctor action-prepare-development action-pbx-inspector action-qualify action-integration-gate action-finish
integration-tests-project: action-doctor action-prepare-development action-pbx-inspector action-integration-project action-finish
desktop-tests: action-doctor action-prepare-development action-desktop-tests action-finish
tests: action-doctor action-local-runtime-tests action-local-studio-tests action-prepare-development action-pbx-inspector action-qualify action-integration-gate action-finish
coverage: action-doctor action-prepare-development action-pbx-inspector action-studio-unit-gate action-runtime-coverage action-studio-coverage action-finish
verify: format-check action-doctor action-tooling-checks action-prepare-development action-qualify action-pbx-inspector action-runtime-unit-gate action-studio-unit-gate action-integration-gate action-runtime-coverage action-studio-coverage action-finish

$(foreach workflow,$(WORKFLOWS),$(eval $(workflow): export PROMETEU_WORKFLOW := $(workflow)))

clean:
	@"$(PYTHON)" scripts/clean.py

# Cleans Runtime and Studio builds and all tooling/build data, including reports.
nuke:
	@"$(PYTHON)" scripts/nuke.py

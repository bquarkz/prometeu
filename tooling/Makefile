PYTHON ?= python3
VENV_PYTHON := .venv/bin/python

.PHONY: help venv dev studio os build build-runtime build-studio qualify-runtime verify clean nuke unit-tests-runtime unit-tests-studio unit-tests integration-tests integration-tests-project desktop-tests tests coverage
.DEFAULT_GOAL := help
.NOTPARALLEL:

venv: $(VENV_PYTHON)

$(VENV_PYTHON):
	"$(PYTHON)" -m venv .venv

help: venv
	@"$(VENV_PYTHON)" scripts/run.py --help

dev:
	@"$(PYTHON)" scripts/dev.py dev

studio os:
	@"$(PYTHON)" scripts/dev.py $@

build build-runtime build-studio qualify-runtime verify unit-tests-runtime unit-tests-studio unit-tests integration-tests integration-tests-project desktop-tests tests coverage: venv
	@"$(VENV_PYTHON)" scripts/run.py $@

clean:
	@"$(PYTHON)" scripts/clean.py

# Cleans Runtime and Studio builds and all tooling/build data, including reports.
nuke:
	@"$(PYTHON)" scripts/nuke.py

PYTHON ?= python3
VENV_PYTHON := .venv/bin/python

.PHONY: help venv dev doctor build build-runtime build-studio qualify-runtime integration integration-headless integration-desktop verify test clean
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

doctor build build-runtime build-studio qualify-runtime integration-headless integration-desktop verify: venv
	@"$(VENV_PYTHON)" scripts/run.py $@

integration: integration-headless

test: venv
	@PYTHONDONTWRITEBYTECODE=1 "$(VENV_PYTHON)" -m unittest discover -s tests -v

clean:
	@"$(PYTHON)" scripts/clean.py

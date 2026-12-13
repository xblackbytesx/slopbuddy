# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 xblackbytesx

# SlopBuddy. Everything runs in Docker; no host toolchain needed.
#
#   make test              unit tests (protocol + app, Robolectric included)
#   make release           the APK to use: optimized, signed with your release key
#                          -> build-output/slopbuddy-release.apk (run make keystore once first)
#   make build             debug APK for development only (slow: debuggable, no R8)
#                          -> build-output/slopbuddy-debug.apk, id com.xblackbytesx.slopbuddy.debug
#   make lint              Android lint
#   make screenshots       render the screens -> build-output/screenshots/
#   make keystore          create the release signing key (once; see CONTRIBUTING.md)
#   make install           adb install the release APK on the connected phone
#   make baseline-profile  record a Baseline Profile on ADB_DEVICE (host:port);
#                          commit app/src/main/generated/baselineProfiles/ afterwards

COMPOSE = docker compose -f docker/docker-compose.yml
ADB_DEVICE ?=

.PHONY: test build release lint screenshots keystore install baseline-profile

test:
	$(COMPOSE) run --rm --build test

build:
	$(COMPOSE) run --rm --build build

release:
	$(COMPOSE) run --rm --build build-release

lint:
	$(COMPOSE) run --rm --build lint

screenshots:
	$(COMPOSE) run --rm --build screenshots

keystore:
	$(COMPOSE) run --rm --build keystore

install:
	adb install -r build-output/slopbuddy-release.apk

baseline-profile:
	@[ -n "$(ADB_DEVICE)" ] || { echo "set ADB_DEVICE=<phone-ip>:<port> (wireless debugging, adb pair first)"; exit 1; }
	ADB_DEVICE=$(ADB_DEVICE) $(COMPOSE) run --rm --build baseline-profile

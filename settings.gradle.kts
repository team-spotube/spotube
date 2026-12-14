/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

rootProject.name = "Spotube"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        mavenLocal()
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // PREFER_SETTINGS, not FAIL_ON_PROJECT_REPOS: Kotlin/JS registers the nodejs.org distribution
    // repository itself when :kotlinNodeJsSetup resolves, and Gradle 9 fails the build over a
    // repository "added by unknown code" in the strict mode. Preferring the settings repositories
    // ignores that registration (Kotlin's own artifacts come from the settings ones below).
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        mavenLocal()
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        maven("https://jitpack.io")
        // Kotlin/JS downloads its Node distribution from nodejs.org through a repository the
        // plugin adds at runtime. With FAIL_ON_PROJECT_REPOS Gradle 9 refuses repositories
        // "added by unknown code" unless they are also declared here, which would fail
        // :plugin_interfaces:jsTest and :js_plugin_example:jsTest at configuration time.
        // Declaring it for Kotlin's own artifacts keeps the JS tasks runnable.
        exclusiveContent {
            forRepository {
                ivy {
                    name = "Node.js distributions (nodejs.org)"
                    url = uri("https://nodejs.org/dist")
                    patternLayout {
                        artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]")
                    }
                    metadataSources {
                        artifact()
                    }
                }
            }
            filter {
                includeModule("org.nodejs", "node")
            }
        }
        // Yarn, which the Kotlin/JS plugin likewise fetches itself (from GitHub releases).
        exclusiveContent {
            forRepository {
                ivy {
                    name = "Yarn distributions (github.com/yarnpkg/yarn)"
                    url = uri("https://github.com/yarnpkg/yarn/releases/download")
                    patternLayout {
                        artifact("v[revision]/[artifact]-v[revision].[ext]")
                    }
                    metadataSources {
                        artifact()
                    }
                }
            }
            filter {
                includeModule("com.yarnpkg", "yarn")
            }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(":composeApp")
include(":plugin_interfaces")
include(":js_plugin_example")
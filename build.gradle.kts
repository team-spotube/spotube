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

plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.composeHotReload) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.jetbrainsKotlinJvm) apply false
    alias(libs.plugins.androidKotlinMultiplatformLibrary) apply false
    alias(libs.plugins.zipline.gradle.plugin) apply false
    alias(libs.plugins.spotubeGradle) apply false
    alias(libs.plugins.uniffi) apply false
    alias(libs.plugins.cargo) apply false
    alias(libs.plugins.mokkery) apply false
    alias(libs.plugins.neucleusFramework) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt)
}

val ktlintVersion = libs.versions.ktlint.get()
val spotlessRatchet = providers.gradleProperty("spotlessRatchetFrom").orNull

spotless {
    if (!spotlessRatchet.isNullOrBlank()) {
        ratchetFrom(spotlessRatchet)
    }
    kotlin {
        target(
            "composeApp/src/**/*.kt",
            "plugin_interfaces/src/**/*.kt",
            "js_plugin_example/src/**/*.kt",
            "buildSrc/src/**/*.kt",
        )
        targetExclude(
            "**/build/**",
            "**/GeneratedThemeProps.kt",
        )
        ktlint(ktlintVersion).setEditorConfigPath(rootProject.file(".editorconfig"))
        suppressLintsFor {
            step = "ktlint"
            shortCode = "standard:package-name"
        }
    }
}

detekt {
    buildUponDefaultConfig.set(true)
    allRules.set(false)
    parallel.set(true)
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline.set(rootProject.file("config/detekt/baseline.xml"))
    source.setFrom(
        files(
            "composeApp/src",
            "plugin_interfaces/src",
            "js_plugin_example/src",
        )
    )
}
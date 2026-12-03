plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "ESJ Zone (轻小说)"
extra["extClass"] = ".EsjZone"
extra["extPkgSuffix"] = "esjzone"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

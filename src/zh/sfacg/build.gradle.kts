plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "SF轻小说 · 菠萝包 (轻小说)"
extra["extClass"] = ".Sfacg"
extra["extPkgSuffix"] = "sfacg"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

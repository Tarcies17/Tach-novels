plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "Hikarinagi 光凪轻小说"
extra["extClass"] = ".Hikarinagi"
extra["extPkgSuffix"] = "hikarinagi"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

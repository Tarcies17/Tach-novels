plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "哔哩轻小说 (轻小说)"
extra["extClass"] = ".Bilinovel"
extra["extPkgSuffix"] = "bilinovel"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

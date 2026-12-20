plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "哔哩轻小说文库 (简体日轻)"
extra["extClass"] = ".Biliwenku"
extra["extPkgSuffix"] = "biliwenku"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

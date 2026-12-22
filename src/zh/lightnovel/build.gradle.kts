plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "轻之国度 (简体日轻)"
extra["extClass"] = ".LightNovel"
extra["extPkgSuffix"] = "lightnovel"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

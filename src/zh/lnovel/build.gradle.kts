plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "轻小说百科 (简体日轻)"
extra["extClass"] = ".LNovel"
extra["extPkgSuffix"] = "lnovel"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

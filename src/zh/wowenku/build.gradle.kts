plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "神凑轻小说文库 (简体日轻)"
extra["extClass"] = ".Wowenku"
extra["extPkgSuffix"] = "wowenku"
extra["extLang"] = "zh"
extra["extVersionCode"] = 2
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

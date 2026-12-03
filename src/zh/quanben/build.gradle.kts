plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "全本小说网 (简体小说)"
extra["extClass"] = ".Quanben"
extra["extPkgSuffix"] = "quanben"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

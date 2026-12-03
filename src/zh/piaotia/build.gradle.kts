plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "飘天文学 (简体小说)"
extra["extClass"] = ".Piaotia"
extra["extPkgSuffix"] = "piaotia"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

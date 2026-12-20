plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "アルファポリス (AlphaPolis 轻小说)"
extra["extClass"] = ".AlphaPolis"
extra["extPkgSuffix"] = "alphapolis"
extra["extLang"] = "ja"
extra["extVersionCode"] = 2
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

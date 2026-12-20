plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "NOVEL DAYS (讲谈社轻小说)"
extra["extClass"] = ".NovelDays"
extra["extPkgSuffix"] = "noveldays"
extra["extLang"] = "ja"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))

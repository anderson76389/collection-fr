import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Mangas Kaï"
    versionCode = 60
    contentWarning = ContentWarning.SAFE
    libVersion = "1.6"
    theme = "origines"

    source {
        id = 4803238581797687746L
        lang = "fr"
        baseUrl = "https://mangaskai.com"
    }
}

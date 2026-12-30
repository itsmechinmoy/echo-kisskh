plugins {
    id("dev.brahmkshatriya.echo.wasm") version "1.0.0"
}

echoExtensionRepo {
    packageId = "dev.brahmkshatriya.echo.extension.kisskh"
    version = "1.0.0"
    versionCode = 1
    minEchoVersion = "0.1.0"

    author("itsmechinmoy", "https://github.com/itsmechinmoy")
    repoUrl = "https://github.com/itsmechinmoy/echo-kisskh"
    license = "GPL-3.0"

    extension("kisskh") {
        name = "KissKH"
        description = "Stream Asian dramas, anime, and movies from KissKH."
        icon = "icon.png"
        tags("video", "drama", "anime", "movies")

        permissions {
            // Multiple mirror domains, CDNs, subtitle hosts, wsrv.nl, and Google Apps Script key APIs.
            http("*")
        }
    }
}

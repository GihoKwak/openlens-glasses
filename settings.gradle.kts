pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "OpenLens"
include(":core", ":android")

// Optional local-only TicketProvider plugin module (configured via local.properties or env var).
// Pass `-PpublicRelease=true` to guarantee a clean public APK without any local plugin.
val skipPrivateTicket = (
    providers.gradleProperty("publicRelease").orNull
        ?: providers.gradleProperty("openlens.publicRelease").orNull
    ).equals("true", ignoreCase = true)
val localPropsFile = file("local.properties")
val privateTicketPath: String? = if (skipPrivateTicket) null else run {
    val fromProps = if (localPropsFile.exists()) {
        java.util.Properties().apply { localPropsFile.inputStream().use(::load) }
            .getProperty("openlens.privateTicketDir")
    } else null
    (fromProps ?: System.getenv("OPENLENS_PRIVATE_TICKET_DIR"))?.trim()?.takeIf { it.isNotEmpty() }
}
if (privateTicketPath != null) {
    val dir = file(privateTicketPath)
    if (dir.isDirectory) {
        include(":ticket-private")
        project(":ticket-private").projectDir = dir
    }
}

import com.aurora.gplayapi.helpers.AppDetailsHelper
import com.aurora.gplayapi.helpers.AuthHelper
import com.aurora.gplayapi.data.models.PlayResponse
import com.aurora.gplayapi.network.IHttpClient
import com.google.gson.Gson
import java.io.File
import java.util.Locale
import java.util.Properties

// Server-side gplayapi query (plain JVM, no Android). Reads credentials from a
// .gplay.local file (EMAIL, AAS_TOKEN) and the spoofed device profile from a
// bundled resource, then prints the program information and availability
// restriction visible to this account for each package.
//
//   gradlew -p harvester/gplay run --args="<path-to-.gplay.local> <pkg> [pkg...]"

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("Usage: run --args=\"<path-to-.gplay.local> <pkg> [pkg...]\"")
        return
    }

    val creds = File(args[0]).readLines()
        .filter { it.contains('=') }
        .associate { line ->
            val eq = line.indexOf('=')
            line.substring(0, eq).trim() to line.substring(eq + 1).trim()
        }
    val email = requireNotNull(creds["EMAIL"]) { "EMAIL missing from credentials file" }
    val aasToken = requireNotNull(creds["AAS_TOKEN"]) { "AAS_TOKEN missing from credentials file" }

    val deviceProperties = Properties().apply {
        val stream = checkNotNull(
            Thread.currentThread().contextClassLoader.getResourceAsStream("device.properties"),
        ) { "device.properties resource missing" }
        stream.use { load(it) }
    }

    val authData = AuthHelper.build(email, aasToken, AuthHelper.Token.AAS, false, deviceProperties, Locale.US)
    val helper = AppDetailsHelper(authData)
    val client = helper.httpClient
    for (pkg in args.drop(1)) println(verifyPackage(pkg, helper, client))
}

private val json = Gson()
private class InvalidDetailsException : Exception()

// The helper collapses unsuccessful responses into AppNotFound. Capture the
// status on this request only, never from the client's shared last-code flow.
internal fun verifyPackage(pkg: String, helper: AppDetailsHelper, client: IHttpClient): String {
    var status: Int? = null
    val observing = object : IHttpClient by client {
        override fun get(url: String, headers: Map<String, String>, params: Map<String, String>): PlayResponse =
            client.get(url, headers, params).also { status = it.code }
    }
    val result = mutableMapOf<String, Any>("packageName" to pkg)
    try {
        val response = helper.using(observing).getDetailsResponseByPackageName(pkg)
        val item = response.item
        val details = item.details.appDetails
        if (status != 200 || !response.hasItem() || item.id != pkg ||
            !item.details.hasAppDetails() || details.packageName != pkg || item.title.isBlank()) {
            throw InvalidDetailsException()
        }
        result["kind"] = if (details.hasTestingProgramInfo()) "present" else "noProgram"
        result["name"] = item.title
        if (item.hasAvailability() && item.availability.hasRestriction()) {
            result["restriction"] = item.availability.restriction
        }
        if (details.hasVersionCode()) result["versionCode"] = details.versionCode
        details.developerName.ifBlank { item.creator }.takeIf { it.isNotBlank() }?.let { result["developer"] = it }
        // Image type 4 is the app icon in the pinned details schema.
        item.imageList.lastOrNull { it.imageType == 4 }?.imageUrl?.takeIf { it.startsWith("https://") }?.let { result["icon"] = it }
    } catch (e: Exception) {
        result["kind"] = if (status == 404) "missing" else "error"
        result["error"] = e.javaClass.simpleName
    }
    status?.let { result["status"] = it }
    return json.toJson(result)
}
